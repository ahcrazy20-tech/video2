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

    /**
     * Finds gaps that actually contain speech energy according to [speechMask] (e.g. from [TimingSnap.speechMask]),
     * allowing a lower [minGap] (12 s) without wasting transcription quota on silence or pure music.
     */
    fun findWithSpeech(
        cues: List<SubCue>,
        totalSec: Double,
        speechMask: BooleanArray,
        frameSec: Double = TimingSnap.FRAME_SEC,
        minGap: Double = 12.0,
        minSpeechShare: Double = 0.08,
        max: Int = MAX_GAPS
    ): List<TranscriptGap> {
        if (totalSec <= 0 || speechMask.isEmpty() || frameSec <= 0.0) return emptyList()
        val candidates = find(cues, totalSec, minGap = minGap, max = Int.MAX_VALUE)
        return candidates.filter { gap ->
            val from = (gap.startSec / frameSec).toInt().coerceIn(0, speechMask.size)
            val to = (gap.endSec / frameSec).toInt().coerceIn(from, speechMask.size)
            if (to <= from) false
            else {
                var speech = 0
                for (i in from until to) if (speechMask[i]) speech++
                speech.toDouble() / (to - from) >= minSpeechShare
            }
        }.sortedByDescending { it.length }.take(max).sortedBy { it.startSec }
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

/**
 * Part boundaries of a long recording: the audio is cut every ~15 minutes, so a sentence spoken across a cut is heard
 * half in each part and often lost or misspelled. Each boundary is transcribed again from a window that overlaps both
 * parts, and the lines near the cut are replaced by the window's lines when that does not lose text.
 */
object ChunkSeams {
    /** Half the width of the re-listened window around a cut. */
    const val WINDOW_SEC = 20.0
    /** Lines touching this much of the cut (each side) are the ones replaced. */
    const val REPLACE_SEC = 6.0

    /** The cut times (seconds from the start) of every part after the first. */
    fun boundaries(partOffsets: List<Double>): List<Double> = partOffsets.drop(1).filter { it > 0 }

    /**
     * Swaps the lines of [existing] that touch [boundary]±[REPLACE_SEC] for the lines of [window] (absolute seconds) that
     * touch it, but only when the window gives at least 80% as much text; otherwise [existing] is returned unchanged.
     */
    fun apply(existing: List<SubCue>, window: List<SubCue>, boundary: Double): List<SubCue> {
        val lo = boundary - REPLACE_SEC
        val hi = boundary + REPLACE_SEC
        fun touches(c: SubCue) = c.endSec > lo && c.startSec < hi
        val old = existing.filter(::touches)
        val fresh = window.filter { it.original.isNotBlank() && touches(it) }
        if (fresh.isEmpty()) return existing
        val oldLen = old.sumOf { it.original.length }
        if (fresh.sumOf { it.original.length } < oldLen * 0.8) return existing
        val remaining = existing.filterNot(::touches)
        // A fresh line may reach past the region into a neighbour the cut did not touch: that neighbour wins, as in a gap merge.
        return TranscriptGaps.merge(remaining, fresh)
    }
}
