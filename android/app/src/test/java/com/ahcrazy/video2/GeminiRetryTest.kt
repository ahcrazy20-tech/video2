package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelCooldowns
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class GeminiRetryTest {
    private fun client(models: MutableList<String>, answer: (Int) -> Pair<Int, String>): ChatClient {
        var n = 0
        val fake = Interceptor { chain ->
            val req = chain.request()
            val b = okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()
            models += Regex("\"model\":\"([^\"]+)\"").find(b)!!.groupValues[1]
            val (code, body) = answer(n++)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
        return ChatClient(OkHttpClient.Builder().addInterceptor(fake).build())
    }
    private val ok = """{"choices":[{"message":{"content":"1. hi"}}]}"""

    @Test fun geminiChainTriesEveryGeminiModel() {
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.1-flash-lite", "gemini-3-flash-preview"), ModelChain.modelsFor("gemini", "x"))
    }

    @Test fun temporaryErrorsWalkTheChainInsteadOfFailingTheBatch() {
        val used = mutableListOf<String>()
        val c = client(used) { n -> if (n < 2) 503 to "overloaded" else 200 to ok }
        assertEquals("1. hi", c.chat("gemini", "k", "s", "u", cooldowns = ModelCooldowns(), sleep = {}))
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-3.6-flash"), used)
    }

    @Test fun anExtraPassAfterTheWholeChainWasBusyStillSucceeds() {
        val used = mutableListOf<String>()
        var slept = 0
        // 500 is switched at once on every model, so the whole chain fails and only the backoff pass can recover.
        val c = client(used) { n -> if (n < 5) 500 to "boom" else 200 to ok }
        assertEquals("1. hi", c.chat("gemini", "k", "s", "u", cooldowns = ModelCooldowns(), sleep = { slept++ }))
        assertEquals(1, slept)
        assertEquals(6, used.size)
    }

    @Test fun dailyQuotaIsNotRetriedWithPauses() {
        val used = mutableListOf<String>()
        var slept = 0
        val c = client(used) { 429 to "quota PerDay exceeded" }
        try { c.chat("gemini", "k", "s", "u", cooldowns = ModelCooldowns(), sleep = { slept++ }); fail() }
        catch (e: IllegalStateException) { assertFalse(e is ChatClient.TransientChatException) }
        assertEquals(0, slept)
    }
}
