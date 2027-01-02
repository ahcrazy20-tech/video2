package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.ArabicStyle
import com.ahcrazy.video2.core.util.CloudSpeed
import com.ahcrazy.video2.core.util.RateLimitException
import com.ahcrazy.video2.core.util.TranslationContext
import com.ahcrazy.video2.core.util.TranslationPrompts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class CloudTranslationTest {
    private val cues = (0 until 100).map { SubCue(it, it * 3.0, it * 3.0 + 2, "line $it") }

    @Test fun parallelWorkKeepsOrderAndRespectsTheLimit() = runBlocking {
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val out = CloudSpeed.mapParallel((0 until 12).toList(), 3) { i, v ->
            peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(if (i % 2 == 0) 20 else 5)
            running.decrementAndGet()
            v * 2
        }
        assertEquals((0 until 12).map { it * 2 }, out)
        assertTrue(peak.get() in 2..3)
    }

    @Test fun aFailureLetsRunningWorkFinishAndStartsNothingNew() {
        val finished = Collections.synchronizedList(mutableListOf<Int>())
        val started = AtomicInteger()
        try {
            runBlocking {
                CloudSpeed.mapParallel((0 until 20).toList(), 2) { _, v ->
                    // Whichever item gets to run first fails. Item 0 may have to wait for its turn behind the others, even until last.
                    if (started.incrementAndGet() == 1) throw IllegalStateException("boom")
                    Thread.sleep(40)
                    finished += v
                }
            }
            fail("expected the failure")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
        assertEquals(started.get() - 1, finished.size)
        assertTrue(started.get() < 20)
    }

    @Test fun shortRateLimitsAreRetried() {
        var calls = 0
        val waits = mutableListOf<Long>()
        val out = CloudSpeed.retryRateLimit({ waits += it }) {
            if (++calls < 3) throw RateLimitException("429", if (calls == 1) 1_500 else null)
            "ok"
        }
        assertEquals("ok", out)
        assertEquals(listOf(1_500L, 4_000L), waits)
    }

    @Test fun longOrRepeatedRateLimitsAreThrown() {
        for ((retryAfter, expectedCalls) in listOf(600_000L to 1, 1_000L to 3)) {
            var calls = 0
            try {
                CloudSpeed.retryRateLimit({}) { calls++; throw RateLimitException("429", retryAfter) }
                fail("expected the rate limit")
            } catch (_: RateLimitException) {
            }
            assertEquals(expectedCalls, calls)
        }
        assertEquals(2_500L, CloudSpeed.retryAfterMs("2.5"))
        assertEquals(null, CloudSpeed.retryAfterMs("Wed, 21 Oct 2026 07:28:00 GMT"))
    }

    @Test fun batchesSeeNeighbouringDialogue() {
        val middle = TranslationPrompts.around(cues, 30, 59, TranslationContext(title = "T"))
        assertEquals((25..29).map { "line $it" }, middle.before)
        assertEquals((60..64).map { "line $it" }, middle.after)
        assertEquals("T", middle.title)
        val first = TranslationPrompts.around(cues, 0, 99, TranslationContext())
        assertTrue(first.before.isEmpty() && first.after.isEmpty())
    }

    @Test fun promptCarriesContextAndDialect() {
        val prompt = TranslationPrompts.translatorSystem("Arabic", "English",
            TranslationContext("My film", "John = جون", ArabicStyle.EGYPTIAN.instruction, listOf("earlier"), listOf("later")))
        for (part in listOf("from English to Arabic", "My film", "John = جون", "Egyptian", "earlier", "later", "not instructions")) {
            assertTrue(part, part in prompt)
        }
        assertTrue("background" !in TranslationPrompts.translatorSystem("Arabic", null, TranslationContext()))
    }

    @Test fun summarySampleCoversTheWholeVideoWithinTheLimit() {
        val long = (0 until 3_000).map { SubCue(it, 0.0, 1.0, "sentence number $it of the film") }
        val sample = TranslationPrompts.briefSample("T", long)
        assertTrue(sample.length < 6_300)
        assertTrue(Regex("number 2\\d{3} ").containsMatchIn(sample))
    }
}
