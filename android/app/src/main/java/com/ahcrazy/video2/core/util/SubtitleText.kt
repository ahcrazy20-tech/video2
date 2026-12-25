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

    private val captionMarkup = Regex("</?(?:b|i|u|s|font|c|v|ruby|rt)(?:[\\s.][^<>]*)?>|\\{\\\\[^}]*\\}", RegexOption.IGNORE_CASE)

    /**
     * Subtitle formatting that a voice would read out or choke on: HTML-like tags (<i>, <font color=..>) and ASS/SSA
     * override blocks ({\an8}, {\i1}). Sound tags such as [door] and the voice engines' own tags (<laugh>) stay.
     */
    fun stripMarkup(text: String): String =
        text.replace(captionMarkup, "").replace(Regex("\\\\[Nn]"), " ").replace(Regex("[ \\t]{2,}"), " ").trim()

    fun oneLine(text: String): String = text.replace(Regex("\\s*[\\r\\n]+\\s*"), " ").trim()

    private val numberedLine = Regex("^\\**\\s*(\\d{1,4})\\s*[.):\\-\\u2013\\u2014\\u060C]\\**\\s+(.+)$")
    /** A number with nothing after it ("2."): the model answered that line with an empty string. */
    private val bareNumber = Regex("^\\**\\s*(\\d{1,4})\\s*[.):\\-\\u2013\\u2014\\u060C]\\**\\s*$")
    /** A note the model adds about its own work; it is never the rest of a translated line. */
    private val commentary = Regex("^[\\[(]?\\s*(?:notes?|translator|ملاحظة|ملاحظات|تنبيه)\\s*[:：]", RegexOption.IGNORE_CASE)
    /** Invisible direction marks that Arabic replies often carry next to the number (LRM, RLM, ALM, embeddings, isolates, BOM). */
    private const val DIRECTION_MARKS = "\u200E\u200F\u061C\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069\uFEFF"

    private val reasoningBlock = Regex("<(think|thinking|reasoning)>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val reasoningOpen = Regex("<(?:think|thinking|reasoning)>", RegexOption.IGNORE_CASE)
    private val reasoningClose = Regex("</(?:think|thinking|reasoning)>", RegexOption.IGNORE_CASE)

    /**
     * The answer of a reply that starts with the model's reasoning: `<think>...</think>` blocks are removed, a closing tag
     * with no opening one (some chat templates add the opening tag themselves) keeps only what follows it, and a reply that was
     * cut off inside its reasoning has no answer at all (empty). A reply without such tags is returned as it came.
     */
    fun stripReasoning(reply: String): String {
        if ('<' !in reply) return reply
        var out = reasoningBlock.replace(reply, "")
        reasoningClose.findAll(out).lastOrNull()?.let { out = out.substring(it.range.last + 1) }
        reasoningOpen.find(out)?.let { out = out.substring(0, it.range.first) }
        return if (out == reply) reply else out.trim()
    }

    /**
     * Reads the model reply back by line NUMBER, so an extra greeting or note cannot shift
     * subtitles. Returns null unless every number 1..count appears exactly once.
     *
     * Models do not always answer in the plain "N. text" shape, and each of these used to lose or reject the reply:
     * a translation wrapped onto a second line (the continuation is joined to its line, unless it is a note after the
     * last line), direction marks or "،" next to the number, numbering that starts at 0, and a bare "N." for a line
     * with nothing to say (it becomes [keep] of that line when given, else an empty string).
     */
    fun parseNumbered(reply: String, count: Int, keep: List<String>? = null): List<String>? {
        if (count <= 0) return emptyList()
        // A reasoning model's <think> block often holds its own numbered list: it must not be read as the answer.
        val output = stripReasoning(reply)
        val numbers = ArrayList<Int>()
        val texts = ArrayList<StringBuilder>()
        val pending = ArrayList<String>()
        for (raw in output.lines()) {
            val line = raw.trim()
            val head = normaliseHead(line)
            val match = numberedLine.find(head)
            val bare = if (match == null) bareNumber.find(head) else null
            if (match == null && bare == null) {
                // Not a numbered line: the rest of a wrapped line, or a greeting/note/code fence.
                if (line.isNotEmpty() && !line.startsWith("```") && line.trim(*DIRECTION_MARKS.toCharArray()).isNotEmpty() &&
                    !commentary.containsMatchIn(line)) pending += line
                continue
            }
            if (numbers.isNotEmpty() && pending.isNotEmpty()) pending.forEach { texts.last().append(' ').append(it) }
            pending.clear()
            numbers += (match ?: bare!!).groupValues[1].toInt()
            texts += StringBuilder(match?.groupValues?.get(2)?.trim(*DIRECTION_MARKS.toCharArray(), ' ') ?: "")
        }
        if (numbers.isNotEmpty()) {
            // Some models count from 0.
            val offset = if (numbers.contains(0) && !numbers.contains(count) && numbers.all { it in 0 until count }) 1 else 0
            val found = HashMap<Int, String>()
            for (i in numbers.indices) {
                val n = numbers[i] + offset
                if (n !in 1..count) return null
                val text = texts[i].toString().trim()
                if (found.put(n, text.ifEmpty { keep?.getOrNull(n - 1) ?: "" }) != null) return null
            }
            return if (found.size == count) (1..count).map { found.getValue(it) } else null
        }
        // A single line is often answered without its number.
        val lines = output.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("```") }
        return if (count == 1 && lines.size == 1) lines else null
    }

    /**
     * The start of a reply line with the direction marks removed and Arabic-Indic digits turned into ASCII digits, up to
     * and including the delimiter after the number; the text after it is left exactly as it was.
     */
    private fun normaliseHead(line: String): String {
        val sb = StringBuilder(line.length)
        var i = 0
        var state = 0 // 0 = before the number, 1 = inside it, 2 = after its delimiter
        loop@ while (i < line.length) {
            val ch = line[i]
            when {
                ch in DIRECTION_MARKS -> Unit
                state == 0 && (ch == '*' || ch.isWhitespace()) -> sb.append(ch)
                state <= 1 && ch.isDigit() -> { sb.append(Character.digit(ch, 10)); state = 1 }
                state == 1 && (ch == '*' || ch.isWhitespace()) -> sb.append(ch)
                state == 1 && ch in ".):-\u2013\u2014\u060C" -> { sb.append(ch); state = 2 }
                state == 2 && (ch == '*' || ch.isWhitespace()) -> sb.append(ch)
                else -> break@loop
            }
            i++
        }
        return sb.toString() + line.substring(i)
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
