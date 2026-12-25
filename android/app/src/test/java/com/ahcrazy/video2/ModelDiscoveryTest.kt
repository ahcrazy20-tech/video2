package com.ahcrazy.video2

import android.content.Context
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelProbe
import com.ahcrazy.video2.core.net.ProviderProfiles
import com.ahcrazy.video2.data.ModelDiscovery
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The daily model list, the three-line Arabic check and the size limit of a provider, with fake providers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class ModelDiscoveryTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val arabic = """{"choices":[{"message":{"content":"1. رايح فين؟\n2. معرفش إيه اللي حصل.\n3. استناني بره."}}]}"""
    private val english = """{"choices":[{"message":{"content":"1. Where are you going?\n2. I do not know.\n3. Wait outside."}}]}"""

    @After fun reset() { ModelChain.live = emptyMap(); ModelChain.rejected = emptySet() }

    /** Every provider in one fake: model lists by host, chat answers by the model asked for. */
    private fun fake(seen: MutableList<String> = mutableListOf()): OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        seen += req.url.host + req.url.encodedPath
        val (code, body) = when {
            req.url.encodedPath.endsWith("/chat/completions") -> {
                val sent = okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()
                when {
                    sent.contains("gpt-oss-120b") -> 200 to arabic
                    sent.contains("gpt-oss-20b") -> 200 to english
                    else -> 429 to "slow down"
                }
            }
            req.url.host.contains("generativelanguage") -> 200 to """{"models":[{"name":"models/gemini-3.8-flash"},{"name":"models/gemini-3.6-flash"},{"name":"models/gemini-3.1-flash-lite"},{"name":"models/gemma-4-31b-it"}]}"""
            req.url.host.contains("groq") -> 200 to """{"data":[{"id":"openai/gpt-oss-120b"},{"id":"openai/gpt-oss-20b"},{"id":"llama-x"}]}"""
            else -> 401 to "no"
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    @Test fun theDailyCheckDropsWhatTheProviderNoLongerListsAndWhatAnswersInEnglish() {
        val prefs = ctx.getSharedPreferences("md-test-1", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val seen = mutableListOf<String>()
        val http = fake(seen)
        val reached = ModelDiscovery.refresh(prefs, { id -> if (id == "groq" || id == "gemini") "k-$id" else null }, now = 1_000L, http = http, chat = ChatClient(http))
        assertEquals(2, reached)
        // Groq lists two of its three chain models; the one that answered in English is out for a week.
        assertEquals(listOf("openai/gpt-oss-120b"), ModelChain.modelsFor("groq", "x"))
        assertTrue(prefs.getBoolean("ok:groq/openai/gpt-oss-120b", false))
        assertEquals(1_000L, prefs.getLong("bad:groq/openai/gpt-oss-20b", 0L))
        // Gemini's list holds three of the five chain models; Gemma is not added by the list (only a real request adds it).
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.1-flash-lite"), ModelChain.modelsFor("gemini", "x"))
        // Providers without a key are never asked, and Gemini's list is not checked with chat requests.
        assertTrue(seen.toString(), seen.none { it.contains("cerebras") || it.contains("nvidia") || it.contains("openrouter") })
        assertTrue(seen.toString(), seen.none { it.contains("generativelanguage") && it.endsWith("/chat/completions") })
    }

    @Test fun workersAiHasNoModelListSoOnlyItsChainIsCheckedWithTheArabicRequest() {
        val prefs = ctx.getSharedPreferences("md-test-cf", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val seen = mutableListOf<String>()
        val http = fake(seen)
        val reached = ModelDiscovery.refresh(prefs, { id -> if (id == "cloudflare") "acc1:tok12345" else null }, now = 1_000L, http = http, chat = ChatClient(http))
        assertEquals(1, reached)
        assertTrue(seen.toString(), seen.all { it == "api.cloudflare.com/client/v4/accounts/acc1/ai/v1/chat/completions" })
        assertEquals(3, seen.size)
        assertTrue(prefs.getBoolean("ok:cloudflare/@cf/openai/gpt-oss-120b", false))
        // The other two answered a limit: no verdict, so they stay in the chain and are checked again another day.
        assertFalse(prefs.contains("bad:cloudflare/@cf/google/gemma-4-26b-a4b-it"))
        assertEquals(3, ModelChain.modelsFor("cloudflare", "x").size)
    }

    @Test fun whatTheDayBeforeFoundIsAppliedAtStartAndAWeekOldRejectionExpires() {
        val prefs = ctx.getSharedPreferences("md-test-2", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        prefs.edit().putStringSet("live:groq", setOf("openai/gpt-oss-120b", "qwen/qwen3.8-27b", "x"))
            .putLong("bad:groq/openai/gpt-oss-120b", 1_000L).commit()
        ModelDiscovery.applyStored(prefs, now = 2_000L)
        assertEquals(listOf("qwen/qwen3.8-27b"), ModelChain.modelsFor("groq", "x"))
        ModelDiscovery.applyStored(prefs, now = 1_000L + 8 * 24 * 3_600_000L)
        assertEquals(listOf("openai/gpt-oss-120b", "qwen/qwen3.8-27b"), ModelChain.modelsFor("groq", "x"))
    }

    @Test fun aListThatCannotBeReadChangesNothing() {
        val prefs = ctx.getSharedPreferences("md-test-3", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val offline = OkHttpClient.Builder().addInterceptor(Interceptor { throw java.io.IOException("offline") }).build()
        assertEquals(0, ModelDiscovery.refresh(prefs, { "k" }, now = 1_000L, http = offline, chat = ChatClient(offline)))
        assertEquals(ModelChain.preferred("groq"), ModelChain.modelsFor("groq", "x"))
    }

    @Test fun anAnswerInArabicPassesAndEnglishOrAMissingModelDoesNot() {
        assertEquals(ModelProbe.Verdict.OK, ModelProbe.verdict(200, "1. رايح فين؟\n2. معرفش إيه اللي حصل.\n3. استناني بره."))
        assertEquals(ModelProbe.Verdict.BAD, ModelProbe.verdict(200, "1. Where are you going?\n2. I do not know.\n3. Wait outside."))
        assertEquals(ModelProbe.Verdict.BAD, ModelProbe.verdict(200, "رايح فين؟"))
        assertEquals(ModelProbe.Verdict.BAD, ModelProbe.verdict(404, "not found"))
        assertEquals(ModelProbe.Verdict.BAD, ModelProbe.verdict(400, "The model `x` does not exist"))
        // A limit, a busy server, a bad key or no connection says nothing about the model.
        for (s in listOf(0, 401, 403, 429, 500, 503)) assertEquals("status $s", ModelProbe.Verdict.UNKNOWN, ModelProbe.verdict(s, "x"))
        assertEquals(ModelProbe.Verdict.UNKNOWN, ModelProbe.verdict(400, "API key not valid"))
    }

    @Test fun aReasoningModelsThinkingBlockIsNotCountedAsTheAnswer() {
        val thinking = "<think>1. maybe\n2. maybe\n3. maybe</think>\n1. Where?"
        assertFalse(ModelProbe.looksArabic(thinking))
    }

    @Test fun onlyGroqHasAPerRequestLimitAndAFortyLineBatchIsOverIt() {
        val bigSystem = "x".repeat(4_000)
        val batch = (1..40).joinToString("\n") { "$it. " + "كلام كتير في السطر ده ".repeat(20) }
        assertTrue(ProviderProfiles.tooLarge("groq", bigSystem, batch))
        assertFalse(ProviderProfiles.tooLarge("groq", "short", "1. hi"))
        assertFalse(ProviderProfiles.tooLarge("gemini", bigSystem, batch))
        assertFalse(ProviderProfiles.tooLarge("cerebras", bigSystem, batch))
    }

    @Test fun askOnceReturnsTheStatusAndTheAnswerWithoutRetrying() {
        var n = 0
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            n++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("x")
                .body("slow down".toResponseBody("text/plain".toMediaType())).build()
        }).build()
        assertEquals(429 to "slow down", ChatClient(http).askOnce("groq", "k", "m", "s", "u"))
        assertEquals(1, n)
        assertEquals(0, ChatClient(OkHttpClient.Builder().addInterceptor(Interceptor { throw java.io.IOException("offline") }).build())
            .askOnce("groq", "k", "m", "s", "u").first)
    }
}
