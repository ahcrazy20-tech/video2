package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.ChunkSeams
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

    private fun line(s: Double, e: Double, t: String) = SubCue(0, s, e, original = t)

    @Test fun seamKeepsRepairedSentenceAcrossTheCut() {
        val existing = listOf(line(0.0, 5.0, "before"), line(895.0, 900.0, "I was going to the"), line(900.0, 904.0, "store yesterday"),
            line(950.0, 955.0, "later"))
        val window = listOf(line(894.0, 901.0, "I was going to the market"), line(901.0, 906.0, "yesterday and then home"))
        val out = ChunkSeams.apply(existing, window, 900.0)
        assertEquals(listOf("before", "I was going to the market", "yesterday and then home", "later"), out.map { it.original })
    }

    @Test fun seamIsIgnoredWhenWindowHeardLess() {
        val existing = listOf(line(895.0, 900.0, "a long complete sentence here"))
        assertEquals(existing, ChunkSeams.apply(existing, listOf(line(896.0, 899.0, "a")), 900.0))
        assertEquals(existing, ChunkSeams.apply(existing, emptyList(), 900.0))
    }

    @Test fun boundariesSkipTheFirstPart() {
        assertEquals(listOf(900.0, 1800.0), ChunkSeams.boundaries(listOf(0.0, 900.0, 1800.0)))
    }
}
