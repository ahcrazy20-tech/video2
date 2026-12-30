package com.ahcrazy.video2.ui.player

import com.ahcrazy.video2.core.model.DubbedInfo
import com.ahcrazy.video2.core.model.SubCue

/** The dub speech may start a little before its caption and run a little past it. */
private const val LEAD_MS = 100L
private const val TAIL_MS = 400L

/**
 * Where the dub is speaking, as (start, end) pairs in ms; the original sound is lowered only inside them and stays at
 * full volume everywhere else (music, effects, gaps). Order of trust: the exact ranges saved with the dub, then the
 * caption times (older dubs saved no ranges), then null = no information, treat the whole file as spoken.
 * A partial dub with nothing saved yet has no spoken part, so the original stays fully audible.
 */
internal fun duckRanges(info: DubbedInfo?, cues: List<SubCue>): List<LongRange>? {
    if (info == null) return null
    if (info.spokenMs.isNotEmpty()) return info.spokenMs.chunked(2).filter { it.size == 2 && it[1] > it[0] }
        .map { (it[0] - LEAD_MS).coerceAtLeast(0)..(it[1] + LEAD_MS) }
    if (info.partial) return emptyList()
    if (cues.isEmpty()) return null
    return cues.map { ((it.startSec * 1000).toLong() - LEAD_MS).coerceAtLeast(0)..((it.endSec * 1000).toLong() + TAIL_MS) }
}

internal fun isDubSpeaking(ranges: List<LongRange>?, positionMs: Long): Boolean =
    ranges == null || ranges.any { positionMs in it.first until it.last }

/** Volume of the original sound: full outside the dubbed lines, [underPercent] while one is spoken. */
internal fun originalVolume(dubAudible: Boolean, underPercent: Int): Float =
    if (dubAudible) (underPercent.coerceIn(0, 100) / 100f) else 1f

/** Half-open intervals. Collapse overlapping lines once instead of scanning the film on each tick. */
internal class SpeechIndex(ranges: List<LongRange>) {
    private val spans = mutableListOf<LongRange>()
    init {
        for (r in ranges.sortedBy { it.first }) {
            if (r.last <= r.first) continue
            val prev = spans.lastOrNull()
            if (prev == null || r.first > prev.last) spans.add(r)
            else if (r.last > prev.last) spans[spans.lastIndex] = prev.first..r.last
        }
    }
    // Wake just before the next voice boundary, including at faster playback speeds.
    fun nextTick(ms: Long, rate: Float): Long {
        val i = spans.binarySearchBy(ms) { it.first }
        val previous = if (i >= 0) i else -i - 2
        val end = spans.getOrNull(previous)?.last
        val boundary = if (end != null && end > ms) end else spans.getOrNull(previous + 1)?.first ?: return 250L
        return ((boundary - ms) / rate.coerceAtLeast(0.1f)).toLong().coerceIn(16L, 250L)
    }

    operator fun contains(ms: Long): Boolean {
        val i = spans.binarySearchBy(ms) { it.first }
        return i >= 0 || (i < -1 && ms < spans[-i - 2].last)
    }
}
