package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue

/** The shown caption piece and how many of its words are "being spoken" by now. */
data class KaraokeLine(val text: String, val lit: Int)

/**
 * Word-by-word highlight while a caption is on screen. The subtitle files carry no word times, so the cue time is shared
 * between its words by their length: an estimate that follows normal speech well, not an exact alignment.
 */
object Karaoke {
    fun at(cues: List<SubCue>, timeSec: Double, translated: Boolean = false, maxChars: Int = SrtCodec.CAPTION_CHARS): KaraokeLine? {
        val cue = cues.firstOrNull { timeSec >= it.startSec && timeSec <= it.endSec } ?: return null
        val text = (if (translated) cue.translated else cue.original).ifBlank { return null }
        val parts = SrtCodec.pieces(text, maxChars)
        val span = (cue.endSec - cue.startSec).coerceAtLeast(0.001)
        val total = parts.sumOf { it.length }.toDouble().coerceAtLeast(1.0)
        var from = cue.startSec
        var index = parts.lastIndex
        var to = cue.endSec
        run {
            var seen = 0.0
            val fraction = ((timeSec - cue.startSec) / span).coerceIn(0.0, 1.0)
            for ((i, part) in parts.withIndex()) {
                val start = seen
                seen += part.length
                if (fraction * total < seen || i == parts.lastIndex) {
                    index = i; from = cue.startSec + span * start / total; to = cue.startSec + span * seen / total
                    break
                }
            }
        }
        val piece = parts[index]
        return KaraokeLine(piece, litWords(piece, from, to, timeSec))
    }

    /** Words (split on spaces) whose estimated start has been reached; at least one while the piece is showing. */
    fun litWords(piece: String, startSec: Double, endSec: Double, timeSec: Double): Int {
        val words = piece.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return 0
        if (endSec <= startSec) return words.size
        val p = ((timeSec - startSec) / (endSec - startSec)).coerceIn(0.0, 1.0)
        val weights = words.map { it.length + 1.0 }
        val total = weights.sum()
        var before = 0.0
        var lit = 0
        for (w in weights) {
            if (before / total <= p) lit++ else break
            before += w
        }
        return lit.coerceIn(1, words.size)
    }
}
