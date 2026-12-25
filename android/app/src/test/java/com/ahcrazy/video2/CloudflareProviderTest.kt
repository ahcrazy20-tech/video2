package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.FailoverAction
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelCooldowns
import com.ahcrazy.video2.core.net.ModelFamily
import com.ahcrazy.video2.core.net.TextRouting
import com.ahcrazy.video2.core.net.TextStage
import com.ahcrazy.video2.data.AppSettings
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Workers AI as one more text provider: the account id lives inside the saved key and inside the URL. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class CloudflareProviderTest {
    private class Seen(val url: String, val auth: String, val model: String)

    private fun client(seen: MutableList<Seen>, answer: (Int) -> Pair<Int, String>): ChatClient {
        var n = 0
        val fake = Interceptor { chain ->
            val req = chain.request()
            val b = okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()
            seen += Seen(req.url.toString(), req.header("Authorization").orEmpty(), Regex("\"model\":\"([^\"]+)\"").find(b)!!.groupValues[1].replace("\\/", "/"))
            val (code, body) = answer(n++)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
        return ChatClient(OkHttpClient.Builder().addInterceptor(fake).build())
    }
    private val ok = """{"choices":[{"message":{"content":"1. hi"}}]}"""

    @Test fun theSavedKeyGivesTheAccountUrlAndTheBearerToken() {
        val (base, token) = ChatClient.target("cloudflare", "abc123:tok-456")
        assertEquals("https://api.cloudflare.com/client/v4/accounts/abc123/ai/v1", base)
        assertEquals("tok-456", token)
        // Every other provider keeps its fixed URL and sends the whole key.
        assertEquals("https://api.cerebras.ai/v1" to "csk-1", ChatClient.target("cerebras", "csk-1"))
    }

    @Test fun aKeyWithoutAnAccountIdIsRefusedWithAClearMessage() {
        for (bad in listOf("justatoken", ":token", "account:")) {
            try { ChatClient.target("cloudflare", bad); fail(bad) } catch (e: IllegalStateException) { assertTrue(e.message!!.contains("ACCOUNT_ID")) }
        }
    }

    @Test fun aRequestGoesToTheAccountUrlWithTheTokenAndTheFirstChainModel() {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { 200 to ok }
        assertEquals("1. hi", c.chat("cloudflare", "acc9:tok9", "s", "u", cooldowns = ModelCooldowns(), sleep = {}))
        assertEquals("https://api.cloudflare.com/client/v4/accounts/acc9/ai/v1/chat/completions", seen.single().url)
        assertEquals("Bearer tok9", seen.single().auth)
        assertEquals("@cf/google/gemma-4-26b-a4b-it", seen.single().model)
    }

    @Test fun anUnknownModelMovesOnToTheNextOneInsteadOfEndingTheProvider() {
        assertEquals(FailoverAction.NEXT_MODEL, ModelChain.classify(400, """{"errors":[{"message":"AiError: No such model @cf/x/y or task","code":5007}]}"""))
        val seen = mutableListOf<Seen>()
        val c = client(seen) { n -> if (n == 0) 400 to """{"errors":[{"message":"No such model @cf/google/gemma-4-26b-a4b-it"}]}""" else 200 to ok }
        assertEquals("1. hi", c.chat("cloudflare", "a:t12345678", "s", "u", cooldowns = ModelCooldowns(), sleep = {}))
        assertEquals(listOf("@cf/google/gemma-4-26b-a4b-it", "@cf/qwen/qwen3.8-27b"), seen.map { it.model })
    }

    @Test fun theSpentDailyAllowanceCountsAsDailyQuota() {
        assertTrue(ChatClient.isQuotaExhausted("""{"errors":[{"message":"you have used up your daily free allocation of 10,000 neurons","code":4006}]}"""))
        assertFalse(ChatClient.isQuotaExhausted("rate limit exceeded"))
    }

    @Test fun itIsOfferedAsAKeyRotatesAndSitsAfterGroqInTheDubOrder() {
        assertTrue(AppSettings.apiKeyRows.any { it.first == "cloudflare" })
        assertTrue("cloudflare" in AppSettings.multiKeyProviders)
        assertTrue(AppSettings.keyStages.any { "cloudflare" in it.third })
        assertEquals(listOf("groq", "cloudflare", "sambanova"), TextRouting.order(listOf("sambanova", "cloudflare", "groq"), TextStage.WORDING))
        assertEquals(listOf("cloudflare"), TextRouting.order(listOf("cloudflare", "cohere"), TextStage.WORDING))
    }

    @Test fun theChainModelsHaveTheirOwnFamilyForTheJudge() {
        assertEquals(listOf("@cf/google/gemma-4-26b-a4b-it", "@cf/qwen/qwen3.8-27b", "@cf/openai/gpt-oss-120b"), ModelChain.modelsFor("cloudflare", "x"))
        assertEquals("google", ModelFamily.ofProvider("cloudflare"))
        assertEquals("alibaba", ModelFamily.of("cloudflare", "@cf/qwen/qwen3.8-27b"))
        assertEquals("openai", ModelFamily.of("cloudflare", "@cf/openai/gpt-oss-120b"))
    }
}
