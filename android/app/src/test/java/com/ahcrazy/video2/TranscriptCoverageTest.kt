package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.TranscriptCoverage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptCoverageTest {
    private fun cues(vararg ranges: Pair<Double, Double>) = ranges.mapIndexed { i, (s, e) -> SubCue(i, s, e, "x") }

    @Test fun shortPartsAreNeverJudged() {
        assertNull(TranscriptCoverage.check(emptyList(), 90.0))
    }

    @Test fun aReplyThatStopsEarlyIsFlaggedWithWhereItStopped() {
        val p = TranscriptCoverage.check(cues(0.0 to 10.0, 300.0 to 320.0), 420.0)
        assertNotNull(p)
        assertEquals(320.0, p!!.at!!, 1e-9)
    }

    @Test fun aWholePartIsFine() {
        assertNull(TranscriptCoverage.check(cues(0.0 to 10.0, 100.0 to 110.0, 200.0 to 210.0, 300.0 to 310.0, 400.0 to 415.0), 420.0))
    }

    @Test fun aLongHoleInTheMiddleIsFlaggedAtItsStart() {
        val p = TranscriptCoverage.check(cues(0.0 to 10.0, 200.0 to 880.0, 880.0 to 900.0), 900.0)
        assertEquals(10.0, p!!.at!!, 1e-9)
    }

    @Test fun overlappingLinesDoNotFakeAHole() {
        // the first line runs long and covers the start of the second
        assertNull(TranscriptCoverage.check(cues(0.0 to 300.0, 100.0 to 120.0, 290.0 to 900.0), 900.0))
    }

    @Test fun emptyRepliesHaveNoPlaceToAgreeOn() {
        val p = TranscriptCoverage.check(emptyList(), 900.0)
        assertNotNull(p)
        assertNull(p!!.at)
    }

    @Test fun twoRepliesStoppingAtTheSamePlaceAgree() {
        assertTrue(TranscriptCoverage.agrees(listOf(320.0), 326.0, 420.0))
        assertTrue(TranscriptCoverage.agrees(listOf(700.0), 722.0, 900.0))
        assertFalse(TranscriptCoverage.agrees(listOf(320.0), 360.0, 420.0))
        assertFalse(TranscriptCoverage.agrees(emptyList(), 320.0, 420.0))
    }
}
