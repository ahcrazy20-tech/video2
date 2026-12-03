package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.TranscriptGaps
import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptGapsTest {
    private fun cue(s: Double, e: Double) = SubCue(0, s, e, original = "x")

    @Test fun findsLongEmptyStretchesOnly() {
        val cues = listOf(cue(0.0, 5.0), cue(10.0, 20.0), cue(70.0, 80.0))
        val gaps = TranscriptGaps.find(cues, totalSec = 120.0)
        assertEquals(listOf(20.0 to 70.0, 80.0 to 120.0), gaps.map { it.startSec to it.endSec })
    }

    @Test fun keepsOnlyTheSixLongestInTimeOrder() {
        val cues = (0 until 10).map { cue(it * 100.0, it * 100.0 + 10 + it) }
        val gaps = TranscriptGaps.find(cues, totalSec = 1000.0)
        assertEquals(6, gaps.size)
        assertEquals(gaps.sortedBy { it.startSec }, gaps)
    }

    @Test fun mergeDropsOverlappingLinesAndReindexes() {
        val existing = listOf(cue(0.0, 10.0), cue(50.0, 60.0))
        val extra = listOf(cue(7.0, 12.0), cue(20.0, 25.0))
        val out = TranscriptGaps.merge(existing, extra)
        assertEquals(listOf(0.0, 20.0, 50.0), out.map { it.startSec })
        assertEquals(listOf(0, 1, 2), out.map { it.index })
    }
}
