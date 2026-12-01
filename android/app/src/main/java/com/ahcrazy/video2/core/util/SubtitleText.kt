package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import java.io.File

/** A cue that matched a search query. */
data class CueHit(val cue: SubCue, val text: String)

/** Pure subtitle text helpers (no Android dependencies, covered by unit tests). */
object SubtitleText {

    // ---- Numbered-line protocol used by the translator and the proofreader ----

    fun numbered(texts: List<String>): String =
        texts.mapIndexed { i, t -> "${i + 1}. ${oneLine(t)}" }.joinToString("\n")

    fun oneLine(text: String): String = text.replace(Regex("\\s*[\\r\\n]+\\s*"), " ").trim()

    private val numberedLine = Regex("^\\**\\s*(\\d{1,4})\\s*[.):\\-]\\**\\s+(.+)$")

    /**
     * Reads the model reply back by line NUMBER, so an extra greeting or note cannot shift
     * subtitles. Returns null unless every number 1..count appears exactly once.
     */
    fun parseNumbered(output: String, count: Int): List<String>? {
        if (count <= 0) return emptyList()
        val found = HashMap<Int, String>()
        for (raw in output.lines()) {
            val match = numberedLine.find(asciiDigitPrefix(raw.trim())) ?: continue
            val number = match.groupValues[1].toInt()
            val text = match.groupValues[2].trim()
            if (number !in 1..count || text.isEmpty()) return null
            if (found.put(number, text) != null) return null
        }
        if (found.size == count) return (1..count).map { found.getValue(it) }
        // A single line is often answered without its number.
        val lines = output.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("```") }
        return if (count == 1 && found.isEmpty() && lines.size == 1) lines else null
    }

    /** Converts Arabic-Indic digits in the leading line number only; the text is left as is. */
    private fun asciiDigitPrefix(line: String): String {
        val end = line.indexOfFirst { !(it.isDigit() || it == '*' || it == ' ') }.let { if (it < 0) line.length else it }
        val head = line.substring(0, end).map { if (it.isDigit()) Character.digit(it, 10).toString() else it.toString() }
        return head.joinToString("") + line.substring(end)
    }

    // ---- Loading and searching ----

    /** Joins the original and translated SRT files into one cue list. */
    fun load(files: Map<String, String>): List<SubCue> {
        fun read(key: String) = files[key]?.let { runCatching { SrtCodec.parse(File(it)) }.getOrNull() }.orEmpty()
        val original = read("orig")
        val translation = read("target")
        return if (original.isEmpty()) translation.map { it.copy(original = "", translated = it.original) }
        else original.mapIndexed { i, c -> c.copy(translated = translation.getOrNull(i)?.original ?: c.translated) }
    }

    /** Case-insensitive, and ignores Arabic diacritics and common letter variants. */
    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text.lowercase()) {
            when (ch) {
                in 'ً'..'ٟ', 'ٰ', 'ـ' -> Unit
                'أ', 'إ', 'آ', 'ٱ' -> out.append('ا')
                'ى' -> out.append('ي')
                'ة' -> out.append('ه')
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    fun search(cues: List<SubCue>, query: String, limit: Int = 50): List<CueHit> {
        val q = normalize(query.trim())
        if (q.length < 2) return emptyList()
        return cues.asSequence().mapNotNull { c ->
            when {
                normalize(c.translated).contains(q) -> CueHit(c, c.translated)
                normalize(c.original).contains(q) -> CueHit(c, c.original)
                else -> null
            }
        }.take(limit).toList()
    }

    // ---- Transcript for the AI assistant ----

    fun stamp(seconds: Double): String {
        val s = seconds.coerceAtLeast(0.0).toLong()
        return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.US, s / 3600, (s / 60) % 60, s % 60)
        else "%02d:%02d".format(java.util.Locale.US, s / 60, s % 60)
    }

    /** Splits the transcript into "[time] text" blocks no longer than maxChars (one cue is never cut). */
    fun transcriptChunks(cues: List<SubCue>, maxChars: Int): List<String> {
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (c in cues) {
            val text = oneLine(c.original.ifBlank { c.translated })
            if (text.isEmpty()) continue
            val line = "[${stamp(c.startSec)}] $text\n"
            if (current.isNotEmpty() && current.length + line.length > maxChars) {
                chunks += current.toString(); current.clear()
            }
            current.append(line)
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks
    }

    private val timeInText = Regex("\\[(?:(\\d{1,2}):)?(\\d{1,3}):([0-5]\\d)")

    /** Every [mm:ss] or [h:mm:ss] mentioned in an AI answer, in seconds, in order. */
    fun timestamps(answer: String): List<Double> = timeInText.findAll(answer).map {
        val (h, m, s) = it.destructured
        ((h.toIntOrNull() ?: 0) * 3600 + m.toInt() * 60 + s.toInt()).toDouble()
    }.distinct().toList()

    /** Segment file names of a local HLS playlist, or null when the playlist is encrypted. */
    fun playlistSegments(playlist: String): List<String>? {
        val lines = playlist.lines().map { it.trim() }
        if (lines.any { it.startsWith("#EXT-X-KEY") && !it.contains("METHOD=NONE") }) return null
        return lines.filter { it.isNotEmpty() && !it.startsWith("#") }
    }
}
