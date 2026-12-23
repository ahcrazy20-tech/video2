package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import kotlin.math.max
import kotlin.math.min

/**
 * Moves the start and end of each line to where the voice really begins and stops. Language models time their lines
 * to the second, so a subtitle (and the dub that follows it) can start or end almost a second off the actor.
 * The loudness of the part is measured in 10 ms frames; a line only moves to a nearby edge of real speech, never far,
 * never over its neighbour, and a part where speech cannot be told from the background (music, constant noise) is left alone.
 * Pure, so it is unit-tested; the audio decoding lives elsewhere.
 */
object TimingSnap {
    const val FRAME_SEC = 0.01
    private const val SEARCH_BEFORE = 1.0
    private const val SEARCH_AFTER = 1.5
    private const val MAX_SHIFT = 1.5
    private const val MIN_QUIET_FRAMES = 12   // a pause of 120 ms separates "before the voice" from speech
    private const val MIN_SPEECH_FRAMES = 4
    private const val PAD_START = 0.06
    private const val PAD_END = 0.12
    private const val MIN_LENGTH = 0.3

    /** Frame loudness in dB (any fixed reference). Returns null when the part has no clear speech/background split. */
    fun speechMask(db: FloatArray): BooleanArray? {
        if (db.size < 500) return null
        val sorted = db.sortedArray()
        val floor = sorted[(sorted.size * 0.15).toInt()]
        val loud = sorted[(sorted.size * 0.90).toInt()]
        if (loud - floor < 15f) return null                  // flat: music bed or constant noise
        val threshold = floor + max(8f, (loud - floor) * 0.3f)
        val mask = BooleanArray(db.size) { db[it] > threshold }
        val share = mask.count { it }.toDouble() / mask.size
        return if (share in 0.08..0.92) mask else null
    }

    fun snap(cues: List<SubCue>, mask: BooleanArray, totalSec: Double = mask.size * FRAME_SEC): List<SubCue> {
        val out = ArrayList<SubCue>(cues.size)
        var previousEnd = 0.0
        for ((i, cue) in cues.withIndex()) {
            val nextStart = cues.getOrNull(i + 1)?.startSec ?: totalSec
            val start = snapStart(cue, mask)?.let { it.coerceIn(max(previousEnd, cue.startSec - MAX_SHIFT), cue.startSec + MAX_SHIFT) } ?: cue.startSec
            var end = snapEnd(cue, mask, start)?.let { it.coerceIn(cue.endSec - MAX_SHIFT, cue.endSec + MAX_SHIFT) } ?: cue.endSec
            end = min(end, max(nextStart - 0.02, start + MIN_LENGTH))
            if (end - start < MIN_LENGTH) end = start + MIN_LENGTH
            previousEnd = end
            out += cue.copy(startSec = start, endSec = end)
        }
        return out
    }

    private fun frame(sec: Double, size: Int) = (sec / FRAME_SEC).toInt().coerceIn(0, size - 1)

    /** First frame of a stretch of speech, after a real pause, near the written start. */
    private fun snapStart(cue: SubCue, m: BooleanArray): Double? {
        val from = frame(cue.startSec - SEARCH_BEFORE, m.size)
        val to = frame(cue.startSec + SEARCH_AFTER, m.size)
        var quiet = if (from == 0) MIN_QUIET_FRAMES else 0
        for (f in from..to) {
            if (!m[f]) { quiet++; continue }
            if (quiet >= MIN_QUIET_FRAMES && runLength(m, f) >= MIN_SPEECH_FRAMES) return max(0.0, f * FRAME_SEC - PAD_START)
            quiet = 0
        }
        return null
    }

    /** Last frame of speech followed by a real pause, near the written end. */
    private fun snapEnd(cue: SubCue, m: BooleanArray, start: Double): Double? {
        val from = frame(max(cue.endSec - SEARCH_AFTER, start), m.size)
        val to = frame(cue.endSec + SEARCH_BEFORE, m.size)
        var best: Int? = null
        var f = from
        while (f <= to) {
            if (m[f] && quietAfter(m, f) >= MIN_QUIET_FRAMES) { best = f; f += MIN_QUIET_FRAMES } else f++
        }
        return best?.let { (it + 1) * FRAME_SEC + PAD_END }
    }

    private fun runLength(m: BooleanArray, from: Int): Int { var n = 0; while (from + n < m.size && m[from + n]) n++; return n }
    private fun quietAfter(m: BooleanArray, from: Int): Int {
        var n = 0
        while (from + 1 + n < m.size && !m[from + 1 + n] && n < MIN_QUIET_FRAMES) n++
        return if (from + 1 + n >= m.size) MIN_QUIET_FRAMES else n
    }
}
