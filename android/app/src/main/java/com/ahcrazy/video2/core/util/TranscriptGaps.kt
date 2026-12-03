package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue

/** A stretch of the video where the transcript has no speech at all: it may be music, or a part the model skipped. */
data class TranscriptGap(val startSec: Double, val endSec: Double) {
    val length: Double get() = endSec - startSec
}

/** Finds long silent stretches in a transcript and merges the lines re-transcribed for them back in. */
object TranscriptGaps {
    const val MIN_GAP_SEC = 25.0
    const val MAX_GAPS = 6
    const val PAD_SEC = 2.0

    /** The longest gaps first (at most [max]), returned in time order. */
    fun find(cues: List<SubCue>, totalSec: Double, minGap: Double = MIN_GAP_SEC, max: Int = MAX_GAPS): List<TranscriptGap> {
        if (totalSec <= 0) return emptyList()
        val sorted = cues.sortedBy { it.startSec }
        val gaps = mutableListOf<TranscriptGap>()
        var cursor = 0.0
        for (c in sorted) {
            if (c.startSec - cursor >= minGap) gaps += TranscriptGap(cursor, c.startSec)
            cursor = maxOf(cursor, c.endSec)
        }
        if (totalSec - cursor >= minGap) gaps += TranscriptGap(cursor, totalSec)
        return gaps.sortedByDescending { it.length }.take(max).sortedBy { it.startSec }
    }

    /** Adds [extra] lines, dropping any that overlap an existing line by more than half of their own length. */
    fun merge(existing: List<SubCue>, extra: List<SubCue>): List<SubCue> {
        val kept = extra.filter { n ->
            val len = (n.endSec - n.startSec).coerceAtLeast(0.01)
            existing.none { e -> minOf(e.endSec, n.endSec) - maxOf(e.startSec, n.startSec) > len / 2 }
        }
        return (existing + kept).sortedBy { it.startSec }.mapIndexed { i, c -> c.copy(index = i) }
    }
}
