package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import java.io.File
import java.util.Locale
import kotlin.math.roundToLong

/** SRT parse/write — port of SubtitleCodec.swift. */
object SrtCodec {
    fun srtTime(sec: Double): String {
        val ms = (sec.coerceAtLeast(0.0) * 1000).roundToLong()
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", ms / 3_600_000, (ms / 60_000) % 60, (ms / 1000) % 60, ms % 1000)
    }

    private fun parseTime(s: String): Double {
        // Some players add screen coordinates after the end time ("00:00:02,000 X1:100 X2:300"): only the first word is a time.
        val p = s.trim().split(Regex("\\s+")).first().replace(',', '.').split(":")
        val n = p.map { it.trim().toDoubleOrNull() ?: 0.0 }
        // "01:02:03,500" is the standard shape; files without the hours ("02:03.500") are common in hand-made subtitles.
        return when (p.size) {
            3 -> n[0] * 3600 + n[1] * 60 + n[2]
            2 -> n[0] * 60 + n[1]
            else -> 0.0
        }
    }

    fun parse(text: String): List<SubCue> {
        val cues = mutableListOf<SubCue>()
        // Old Mac files end their lines with a lone CR; a byte order mark may sit in front of the first number.
        val blocks = text.replace("\r\n", "\n").replace('\r', '\n').removePrefix("\uFEFF").split(Regex("\n\\s*\n"))
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val timeLine = lines.firstOrNull { it.contains("-->") } ?: continue
            val idx = lines.indexOf(timeLine)
            val parts = timeLine.split("-->")
            if (parts.size != 2) continue
            val body = lines.drop(idx + 1).joinToString("\n")
            cues += SubCue(cues.size, parseTime(parts[0]), parseTime(parts[1]), original = body)
        }
        return cues
    }

    fun parse(file: File): List<SubCue> = if (file.exists()) parse(file.readText()) else emptyList()

    /** mode: "original" | "translated" | "bilingual" */
    fun write(cues: List<SubCue>, mode: String): String {
        val sb = StringBuilder()
        cues.forEachIndexed { i, c ->
            val text = when (mode) {
                "translated" -> c.translated.ifBlank { c.original }
                "bilingual" -> listOf(c.original, c.translated).filter { it.isNotBlank() }.joinToString("\n")
                else -> c.original
            }
            sb.append(i + 1).append("\n")
                .append(srtTime(c.startSec)).append(" --> ").append(srtTime(c.endSec)).append("\n")
                .append(text).append("\n\n")
        }
        return sb.toString()
    }

    /**
     * The text to show at [timeSec]. A long cue is shown piece by piece (about [maxChars] each) as
     * the cue plays, so the screen never cuts it with "…" and never covers the picture.
     */
    fun cueAt(cues: List<SubCue>, timeSec: Double, translated: Boolean = false, maxChars: Int = CAPTION_CHARS, hold: Boolean = false): String? {
        val cue = cues.firstOrNull { timeSec >= it.startSec && timeSec <= it.endSec } ?: return if (hold) heldAt(cues, timeSec, translated, maxChars) else null
        val text = (if (translated) cue.translated else cue.original).ifBlank { return null }
        return pieceAt(text, cue.startSec, cue.endSec, timeSec, maxChars)
    }

    /** With no cue at [timeSec]: the cue that just ended while its text is still being read (see [CaptionHold]), else null. */
    private fun heldAt(cues: List<SubCue>, timeSec: Double, translated: Boolean, maxChars: Int): String? {
        var before: SubCue? = null
        var nextStart: Double? = null
        for (c in cues) {
            if (c.startSec <= timeSec) { if (before == null || c.startSec > before.startSec) before = c }
            else if (nextStart == null || c.startSec < nextStart) nextStart = c.startSec
        }
        val cue = before ?: return null
        val text = (if (translated) cue.translated else cue.original).ifBlank { return null }
        if (timeSec > CaptionHold.holdUntil(text, cue.startSec, cue.endSec, nextStart)) return null
        return pieceAt(text, cue.startSec, cue.endSec, cue.endSec, maxChars)
    }

    const val CAPTION_CHARS = 84

    /** Splits [text] at sentence or comma ends (then spaces) into pieces of at most [maxChars]. */
    fun pieces(text: String, maxChars: Int = CAPTION_CHARS): List<String> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return listOf(clean)
        val out = mutableListOf<String>()
        var rest = clean
        while (rest.length > maxChars) {
            val window = rest.substring(0, maxChars + 1)
            // Prefer a sentence end, then a comma, then any space; never cut a word in half.
            val cut = listOf(".!?؟…", ",،;؛:").firstNotNullOfOrNull { marks ->
                window.indices.reversed().firstOrNull { i -> i >= maxChars / 3 && window[i] in marks &&
                    (i + 1 >= window.length || window[i + 1] == ' ') }?.plus(1)
            } ?: window.lastIndexOf(' ').takeIf { it > 0 } ?: maxChars
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out.filter { it.isNotEmpty() }
    }

    /** Long transcript cues become several timed cues (time shared by length); short ones stay as they are. */
    fun splitLong(cues: List<SubCue>, maxChars: Int = CAPTION_CHARS): List<SubCue> {
        val out = mutableListOf<SubCue>()
        for (c in cues) {
            val parts = pieces(c.original, maxChars)
            if (parts.size == 1 || c.endSec <= c.startSec) { out += c.copy(index = out.size); continue }
            val total = parts.sumOf { it.length }.toDouble()
            var t = c.startSec
            parts.forEachIndexed { i, part ->
                val end = if (i == parts.lastIndex) c.endSec else t + (c.endSec - c.startSec) * part.length / total
                out += c.copy(index = out.size, startSec = t, endSec = end, original = part, translated = "")
                t = end
            }
        }
        return out
    }

    /** The piece of a long cue that belongs to [timeSec], with time shared by piece length. */
    fun pieceAt(text: String, startSec: Double, endSec: Double, timeSec: Double, maxChars: Int = CAPTION_CHARS): String {
        val parts = pieces(text, maxChars)
        if (parts.size == 1 || endSec <= startSec) return parts.first()
        val fraction = ((timeSec - startSec) / (endSec - startSec)).coerceIn(0.0, 1.0)
        val total = parts.sumOf { it.length }.toDouble()
        var seen = 0.0
        for (part in parts) {
            seen += part.length
            if (fraction * total < seen) return part
        }
        return parts.last()
    }
}
