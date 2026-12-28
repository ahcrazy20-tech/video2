package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.StageTime
import com.ahcrazy.video2.data.dubbing.BatchClock
import com.ahcrazy.video2.data.dubbing.timedStep
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class StageTimeTest {
    @Test fun durationsAreWrittenInTheUnitThatReadsBest() {
        assertEquals("0.0 s", StageTime.format(0))
        assertEquals("0.0 s", StageTime.format(-5))
        assertEquals("0.8 s", StageTime.format(800))
        assertEquals("37 s", StageTime.format(37_400))
        assertEquals("4 min 10 s", StageTime.format(250_000))
        assertEquals("1 h 2 min", StageTime.format(3_725_000))
    }

    @Test fun aStepAskedSideBySideSaysHowMuchFasterItWas() {
        assertEquals("script pass: 6 batches, 5 min 0 s of requests in 2 min 0 s (2.5x, up to 3 at once)",
            StageTime.batches("script pass", 6, 300_000, 120_000, 3))
        // One batch after another can never be reported as slower than itself.
        assertTrue(StageTime.batches("x", 2, 900, 1000, 1).contains("(1.0x,"))
    }

    @Test fun aRoundAsksAtMostTheLimitAtOnceAndEveryItemIsDone() = runBlocking<Unit> {
        val active = AtomicInteger(); val peak = AtomicInteger(); val done = AtomicInteger()
        val clock = BatchClock("test", 3)
        clock.round((1..3).toList()) {
            peak.updateAndGet { p -> maxOf(p, active.incrementAndGet()) }
            delay(80)
            active.decrementAndGet(); done.incrementAndGet()
        }
        assertEquals(3, done.get())
        assertEquals(3, peak.get())
    }

    @Test fun aTimedStepGivesBackItsResultAndPassesFailuresOn() = runBlocking<Unit> {
        assertEquals(7, timedStep("answer") { 7 })
        try { timedStep<Unit>("broken") { throw IllegalStateException("no") }; fail("must rethrow") } catch (e: IllegalStateException) { assertEquals("no", e.message) }
    }
}
