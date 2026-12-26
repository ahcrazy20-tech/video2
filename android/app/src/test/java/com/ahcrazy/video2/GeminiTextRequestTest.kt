package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.GeminiThinking
import com.ahcrazy.video2.core.net.TextTrace
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.data.GeminiAttempt
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Gemini text request: no temperature, a thinking level per stage, one retry when a model refuses it, a cut for a hanging attempt. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class GeminiTextRequestTest {
    private class Seen(val body: String, val callLimitNanos: Long)

    private val ok = """{"choices":[{"message":{"content":"1. hi"}}]}"""

    @Before fun fresh() = GeminiThinking.forgetRefusals()

    private fun client(seen: MutableList<Seen>, answer: (Int) -> Pair<Int, String>): ChatClient {
        var n = 0
        val fake = Interceptor { chain ->
            val req = chain.request()
            seen += Seen(okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8(), chain.call().timeout().timeoutNanos())
            val (code, body) = answer(n++)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
        return ChatClient(OkHttpClient.Builder().addInterceptor(fake).build())
    }

    @Test fun noTemperatureIsSentAndNoThinkingLevelUnlessAsked() {
        val seen = mutableListOf<Seen>()
        val r = client(seen) { 200 to ok }.geminiAttempt("k", "gemini-3.8-flash", "s", "u")
        assertEquals(GeminiAttempt.Text("1. hi"), r)
        assertFalse(seen.single().body.contains("temperature"))
        assertFalse(seen.single().body.contains("reasoning_effort"))
    }

    @Test fun theThinkingLevelIsSentWhenAsked() {
        val seen = mutableListOf<Seen>()
        client(seen) { 200 to ok }.geminiAttempt("k", "gemini-3.8-flash", "s", "u", effort = GeminiThinking.LOW)
        assertTrue(seen.single().body.contains("\"reasoning_effort\":\"low\""))
        assertFalse(seen.single().body.contains("temperature"))
    }

    @Test fun aModelThatRefusesTheLevelIsAskedAgainWithoutItAndRemembered() {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { n -> if (n == 0) 400 to """{"error":{"code":400,"message":"Unknown name \"reasoning_effort\": Cannot find field."}}""" else 200 to ok }
        val first = c.geminiAttempt("k", "gemma-test-1", "s", "u", effort = GeminiThinking.LOW)
        assertEquals(GeminiAttempt.Text("1. hi"), first)
        assertEquals(2, seen.size)
        assertTrue(seen[0].body.contains("reasoning_effort"))
        assertFalse(seen[1].body.contains("reasoning_effort"))
        // The next request to that model goes straight without the field.
        c.geminiAttempt("k", "gemma-test-1", "s", "u", effort = GeminiThinking.LOW)
        assertEquals(3, seen.size)
        assertFalse(seen[2].body.contains("reasoning_effort"))
        // Another model is still asked with it.
        c.geminiAttempt("k", "gemini-3.8-flash", "s", "u", effort = GeminiThinking.LOW)
        assertTrue(seen[3].body.contains("reasoning_effort"))
    }

    @Test fun anotherBadRequestIsNotAskedTwice() {
        val seen = mutableListOf<Seen>()
        val r = client(seen) { 400 to """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key."}}""" }
            .geminiAttempt("k", "gemini-3.8-flash", "s", "u", effort = GeminiThinking.LOW)
        assertEquals(1, seen.size)
        assertEquals(400, (r as GeminiAttempt.Error).status)
        assertFalse(GeminiThinking.refusedBy("gemini-3.8-flash"))
    }

    @Test fun anAttemptLimitCutsAHangingRequest() {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { 200 to ok }
        c.geminiAttempt("k", "gemini-3.8-flash", "s", "u", timeoutMs = 45_000L)
        c.geminiAttempt("k", "gemini-3.8-flash", "s", "u")
        assertEquals(45_000_000_000L, seen[0].callLimitNanos)
        assertEquals(0L, seen[1].callLimitNanos)
    }

    @Test fun aTimedOutAttemptIsAnErrorWithAPlainReason() {
        val fake = Interceptor { throw java.net.SocketTimeoutException("timeout") }
        val c = ChatClient(OkHttpClient.Builder().addInterceptor(fake).build())
        val r = c.geminiAttempt("k", "gemini-3.8-flash", "s", "u", timeoutMs = 45_000L) as GeminiAttempt.Error
        assertEquals(0, r.status)
        assertEquals("no answer within 45 s", r.body)
    }

    @Test fun translationThinksALittleAndTheTextStepsThinkLess() {
        assertEquals("medium", GeminiThinking.forStage(UsageStage.TRANSLATE))
        assertEquals("low", GeminiThinking.forStage(UsageStage.REVIEW))
        assertEquals("low", GeminiThinking.forStage(UsageStage.DUB_ANALYSIS))
        assertNull(GeminiThinking.forStage(UsageStage.TTS))
    }

    @Test fun theLogNamesAFailedAttemptWithStatusTimeAndGooglesOwnWords() {
        val body = """{"error":{"code":429,"message":"You exceeded your current quota, please check your plan.","status":"RESOURCE_EXHAUSTED"}}"""
        assertEquals("gemini/gemini-3.8-flash HTTP 429 in 1.2 s: You exceeded your current quota, please check your plan.",
            TextTrace.attempt("gemini-3.8-flash", GeminiAttempt.Error(429, body), 1_200))
        assertEquals("gemini/m no answer in 45.0 s: no answer within 45 s", TextTrace.attempt("m", GeminiAttempt.Error(0, "no answer within 45 s"), 45_000))
    }

    @Test fun anOrdinarySuccessIsNotLoggedButASlowOneIs() {
        assertNull(TextTrace.attempt("m", GeminiAttempt.Text("x"), 3_000))
        assertEquals("gemini/m answered slowly, 21.5 s", TextTrace.attempt("m", GeminiAttempt.Text("x"), 21_500))
    }

    @Test fun aProviderWithNoAnswerSaysWhy() {
        assertEquals("groq gave no answer after 2 s: HTTP 413: too large",
            TextTrace.noAnswer("groq", 2_000, 100_000, "HTTP 413: too large", emptyReply = false))
        assertEquals("gemini gave no answer after 100 s: no answer within 100 s",
            TextTrace.noAnswer("gemini", 100_000, 100_000, null, emptyReply = false))
        assertEquals("cerebras gave no answer after 1 s: empty reply",
            TextTrace.noAnswer("cerebras", 1_000, 100_000, null, emptyReply = true))
    }

    @Test fun providersWithAKeyAreListedWithTheirCount() {
        assertEquals("gemini x9, groq x1", TextTrace.providers(linkedMapOf("gemini" to 9, "groq" to 1, "cohere" to 0)))
        assertEquals("none", TextTrace.providers(emptyMap()))
        assertEquals("gemini/m refused this text in 0.6 s (Google's content filter, PROHIBITED_CONTENT)",
            TextTrace.attempt("m", GeminiAttempt.refused("PROHIBITED_CONTENT"), 600))
    }

    @Test fun anEmptyAnswerSaysWhyGoogleLeftItEmpty() {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { 200 to """{"choices":[{"finish_reason":"length","message":{"content":""}}]}""" }
        assertEquals(GeminiAttempt.Error(0, "empty reply (finish_reason=length)"), c.geminiAttempt("k", "gemini-3.8-flash", "s", "u"))
        val none = client(seen) { 200 to """{"choices":[]}""" }
        assertEquals(GeminiAttempt.Error(0, "empty reply (no choices in the answer)"), none.geminiAttempt("k", "gemini-3.8-flash", "s", "u"))
    }

    @Test fun aTextTheSafetyFilterRefusedIsMarkedBlockedAndNotRetriedLikeAHiccup() {
        val seen = mutableListOf<Seen>()
        val c = client(seen) { 200 to """{"choices":[{"finish_reason":"content_filter","message":{"role":"assistant"}}]}""" }
        val r = c.geminiAttempt("k", "gemini-3.8-flash", "s", "u") as GeminiAttempt.Error
        assertTrue(r.blocked)
        assertEquals("blocked: content_filter", r.body)
        // What Google really sends (log of build 536): the reason comes after the word, and it was read as a broken model.
        val real = client(seen) { 200 to """{"choices":[{"finish_reason":"content_filter: PROHIBITED_CONTENT","message":{"role":"assistant"}}]}""" }
        assertEquals(GeminiAttempt.refused("PROHIBITED_CONTENT"), real.geminiAttempt("k", "gemini-3.8-flash", "s", "u"))
        // An answer the filter cut in the middle is a refusal too, not a translation with missing lines.
        val cut = client(seen) { 200 to """{"choices":[{"finish_reason":"content_filter: PROHIBITED_CONTENT","message":{"content":"1. سطر"}}]}""" }
        assertTrue((cut.geminiAttempt("k", "gemini-3.8-flash", "s", "u") as GeminiAttempt.Error).blocked)
        assertFalse(GeminiAttempt.Error(0, "empty reply (finish_reason=stop)").blocked)
        assertFalse(GeminiAttempt.Error(503, "blocked: x").blocked)
    }
}
