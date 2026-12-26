package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.ModelBench
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A model that keeps failing waits at the end of the line; one answer puts it back. */
class ModelBenchTest {
    private var now = 1_000_000L
    private val bench = ModelBench { now }

    @Test fun threeFailuresInARowBenchAModelForTenMinutes() {
        assertFalse(bench.strike("helium"))
        assertFalse(bench.strike("helium"))
        assertFalse(bench.isBenched("helium"))
        assertTrue("the third failure benches it", bench.strike("helium"))
        assertTrue(bench.isBenched("helium"))
        assertEquals(10, bench.minutesLeft("helium"))
        assertFalse("another model is not affected", bench.isBenched("3.8-flash"))
        now += 10 * 60_000L + 1
        assertFalse("the rest is over", bench.isBenched("helium"))
    }

    @Test fun failuresWhileItRestsDoNotExtendTheRest() {
        repeat(3) { bench.strike("helium") }
        now += 60_000L
        assertFalse(bench.strike("helium")) // an attempt that was already in flight
        assertEquals(9, bench.minutesLeft("helium"))
    }

    @Test fun afterTheRestOneFailureBenchesItAgainForTwiceAsLong() {
        repeat(3) { bench.strike("helium") }
        now += 10 * 60_000L + 1
        assertTrue(bench.strike("helium"))
        assertEquals(20, bench.minutesLeft("helium"))
        now += 20 * 60_000L + 1
        assertTrue(bench.strike("helium"))
        assertEquals(40, bench.minutesLeft("helium"))
        now += 40 * 60_000L + 1
        assertTrue(bench.strike("helium"))
        assertEquals("never more than an hour", 60, bench.minutesLeft("helium"))
    }

    @Test fun anAnswerPutsTheModelBackAndTheNextRestIsShortAgain() {
        repeat(3) { bench.strike("helium") }
        bench.success("helium")
        assertFalse(bench.isBenched("helium"))
        assertFalse("strikes start from zero", bench.strike("helium"))
        assertFalse(bench.strike("helium"))
        assertTrue(bench.strike("helium"))
        assertEquals(10, bench.minutesLeft("helium"))
    }

    @Test fun theDailyCheckCanBenchAModelForHours() {
        bench.bench("gemini-3.6-flash", now + 3 * 3_600_000L)
        assertTrue(bench.isBenched("gemini-3.6-flash"))
        assertEquals(180, bench.minutesLeft("gemini-3.6-flash"))
        bench.success("gemini-3.6-flash")
        assertFalse(bench.isBenched("gemini-3.6-flash"))
    }
}
