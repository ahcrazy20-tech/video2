package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.ChatClient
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
class KeyRotationTest {
    private val ok = """{"choices":[{"message":{"content":"1. hi"}}]}"""
    private fun client(seen: MutableList<String>, answer: (String, Int) -> Pair<Int, String>): ChatClient {
        var n = 0
        val fake = Interceptor { chain ->
            val req = chain.request()
            val key = req.header("Authorization")!!.removePrefix("Bearer ")
            seen += key
            val (code, body) = answer(key, n++)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
        return ChatClient(OkHttpClient.Builder().addInterceptor(fake).build())
    }

    @Test fun aLimitedKeyHandsOverToTheNextKeyWithoutWaiting() {
        val seen = mutableListOf<String>()
        var slept = 0
        val c = client(seen) { key, _ -> if (key == "key-A-12345") 429 to "slow down" else 200 to ok }
        val out = c.chatKeys("cerebras", listOf("key-A-12345", "key-B-12345"), "s", "u", cooldowns = ModelCooldowns(), sleep = { slept++ })
        assertEquals("1. hi", out)
        assertEquals(listOf("key-A-12345", "key-B-12345"), seen.distinct())
        assertEquals(0, slept)
    }

    @Test fun aRejectedKeyIsSkipped() {
        val seen = mutableListOf<String>()
        val c = client(seen) { key, _ -> if (key == "bad-key-1234") 401 to "no" else 200 to ok }
        assertEquals("1. hi", c.chatKeys("cohere", listOf("bad-key-1234", "good-key-1234"), "s", "u", cooldowns = ModelCooldowns(), sleep = {}))
    }

    @Test fun aRestingKeyDoesNotBlockAnotherKey() {
        val cool = ModelCooldowns()
        val seen = mutableListOf<String>()
        val c = client(seen) { key, _ -> if (key == "key-A-12345") 429 to "slow" else 200 to ok }
        c.chatKeys("cerebras", listOf("key-A-12345", "key-B-12345"), "s", "u", cooldowns = cool, sleep = {})
        seen.clear()
        c.chatKeys("cerebras", listOf("key-A-12345", "key-B-12345"), "s", "u", cooldowns = cool, sleep = {})
        assertEquals("key-B-12345", seen.first()) // the resting key goes last
    }

    @Test fun everyKeyFailingStillBacksOffThenFails() {
        val seen = mutableListOf<String>()
        var slept = 0
        val c = client(seen) { _, _ -> 500 to "down" }
        assertThrows(IllegalStateException::class.java) {
            c.chatKeys("sambanova", listOf("key-A-12345", "key-B-12345"), "s", "u", cooldowns = ModelCooldowns(), sleep = { slept++ })
        }
        assertEquals(3, slept)
    }
}
