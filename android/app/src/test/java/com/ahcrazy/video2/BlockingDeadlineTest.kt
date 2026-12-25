package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.ModelCooldowns
import com.ahcrazy.video2.core.util.BlockingDeadline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The dub's text steps had a 100 s limit that did not cut anything: `withTimeoutOrNull` around a blocking request chain only
 * returned after the chain itself had finished (a probe with a 3 s blocking call and a 0.5 s limit returned after 3.0 s).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlockingDeadlineTest {
    @Test fun aBlockingCallIsCutAtTheDeadline() = runBlocking<Unit> {
        val start = System.nanoTime()
        val answer = BlockingDeadline.run(300) { Thread.sleep(5_000); "late" }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertNull(answer)
        assertTrue("took $ms ms", ms < 2_000)
    }

    @Test fun aQuickCallKeepsItsAnswer() = runBlocking<Unit> {
        assertEquals("ok", BlockingDeadline.run(5_000) { "ok" })
    }

    @Test fun anAnswerlessCallIsNullAndErrorsAreNotSwallowed() = runBlocking<Unit> {
        assertNull(BlockingDeadline.run<String>(5_000) { null })
        try {
            BlockingDeadline.run<String>(5_000) { throw IllegalStateException("boom") }
            fail("the error must come out")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
    }

    @Test fun cancellingTheCallerCutsTheBlockingCallToo() = runBlocking<Unit> {
        val job = launch(Dispatchers.Default) { BlockingDeadline.run(60_000) { Thread.sleep(10_000); "late" } }
        delay(200)
        job.cancel()
        withTimeout(2_000) { job.join() }
    }

    // ---- the chat client stops walking its model chain once the caller gave up ----------------------------------

    private fun client(requests: AtomicInteger, interruptOnFirst: Boolean): ChatClient {
        val fake = Interceptor { chain ->
            if (requests.getAndIncrement() == 0 && interruptOnFirst) Thread.currentThread().interrupt()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("x")
                .body("down".toResponseBody("application/json".toMediaType())).build()
        }
        return ChatClient(OkHttpClient.Builder().addInterceptor(fake).build())
    }

    @Test fun anInterruptedCallerDoesNotTryTheNextModels() {
        val requests = AtomicInteger()
        var failure: Throwable? = null
        val t = thread {
            try { client(requests, interruptOnFirst = true).chatKeys("groq", listOf("key-A-12345"), "s", "u", cooldowns = ModelCooldowns(), sleep = {}) }
            catch (e: Throwable) { failure = e }
        }
        t.join(5_000)
        assertFalse(t.isAlive)
        assertTrue("got $failure", failure is InterruptedException)
        assertEquals(1, requests.get()) // before: every model of the chain was still asked, one slow request after another
    }

    @Test fun anInterruptDuringTheBackOffWaitStopsIt() {
        val requests = AtomicInteger()
        var failure: Throwable? = null
        val t = thread {
            try { client(requests, interruptOnFirst = false).chatKeys("groq", listOf("key-A-12345"), "s", "u", cooldowns = ModelCooldowns()) }
            catch (e: Throwable) { failure = e }
        }
        Thread.sleep(500) // every model answered 500; the client is now in its 5 s wait before the next pass
        t.interrupt()
        t.join(3_000)
        assertFalse("still waiting", t.isAlive)
        assertTrue("got $failure", failure is InterruptedException)
    }
}
