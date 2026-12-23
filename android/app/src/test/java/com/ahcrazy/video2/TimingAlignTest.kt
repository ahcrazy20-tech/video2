package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.TimingSnap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The whole-minute offset estimate that runs before each line is snapped to its voice. */
class TimingAlignTest {
    /** Utterances of 2 s start at these times (unevenly spaced, like real dialogue: a regular pattern could not be told from itself shifted). */
    private fun starts(seconds: Int): List<Double> {
        val gaps = doubleArrayOf(3.7, 5.3, 4.1, 6.9, 3.3, 4.7, 5.9)
        val out = ArrayList<Double>()
        var s = 1.0
        var k = 0
        while (s + 2.0 < seconds) { out += s; s += gaps[k++ % gaps.size] }
        return out
    }

    /** [seconds] of 10 ms frames: quiet (30 dB) except the utterances (70 dB). */
    private fun db(seconds: Int): FloatArray {
        val a = FloatArray(seconds * 100) { 30f }
        for (s in starts(seconds)) for (f in (s * 100).toInt() until ((s + 2.0) * 100).toInt()) a[f] = 70f
        return a
    }

    private fun lines(shift: Double, seconds: Int): List<SubCue> =
        starts(seconds).mapIndexed { i, s -> SubCue(i, s + shift, s + 2.0 + shift, original = "x$i") }

    @Test fun aModelThatRunsLateByMoreThanTheSearchRangeIsBroughtBack() {
        val mask = TimingSnap.speechMask(db(300))!!
        val late = lines(1.6, 300)
        val aligned = TimingSnap.align(late, mask)
        starts(300).forEachIndexed { i, s -> assertEquals(s, aligned.cues[i].startSec, 0.1) }
        assertTrue(aligned.moved > 0)
        assertEquals(-1.6, aligned.largest, 0.1)
    }

    @Test fun anEarlyModelIsBroughtBackToo() {
        val mask = TimingSnap.speechMask(db(300))!!
        val aligned = TimingSnap.align(lines(-1.0, 300), mask)
        starts(300).forEachIndexed { i, s -> assertEquals(s, aligned.cues[i].startSec, 0.1) }
    }

    @Test fun timesThatAreAlreadyRightAreNotMoved() {
        val mask = TimingSnap.speechMask(db(300))!!
        val exact = lines(0.0, 300)
        val aligned = TimingSnap.align(exact, mask)
        assertEquals(0, aligned.moved)
        assertEquals(exact, aligned.cues)
    }

    @Test fun aGrowingDriftIsFollowedWindowByWindow() {
        val mask = TimingSnap.speechMask(db(600))!!
        val drifting = lines(0.0, 600).map { it.copy(startSec = it.startSec + it.startSec / 600 * 2.4, endSec = it.endSec + it.startSec / 600 * 2.4) }
        val aligned = TimingSnap.align(drifting, mask)
        val truth = starts(600)
        val worst = drifting.indices.maxOf { kotlin.math.abs(aligned.cues[it].startSec - truth[it]) }
        assertTrue("worst error $worst", worst < 0.5)
    }

    @Test fun aWindowWithTooFewLinesTakesItsNeighboursShift() {
        val mask = TimingSnap.speechMask(db(300))!!
        // lines only in the first two minutes, one stray line far later
        val late = lines(1.2, 300).filter { it.startSec < 120 } + SubCue(99, 250.0, 252.0, original = "stray")
        val aligned = TimingSnap.align(late, mask)
        assertEquals(-1.2, aligned.offsets.last(), 0.1)
    }

    @Test fun noLinesAreNoWork() {
        val mask = TimingSnap.speechMask(db(300))!!
        assertTrue(TimingSnap.align(emptyList(), mask).cues.isEmpty())
    }
}
