package com.ahcrazy.video2.core.net

import com.ahcrazy.video2.core.model.SubCue
import org.json.JSONObject
import kotlin.math.ceil

/**
 * Cohere Transcribe 2 (speech to text, hosted on api.cohere.com): what is asked and how the answer becomes caption lines,
 * with no network. The request is a multipart POST with `model`, `language` (required: `auto` or an ISO-639-1 code), `file`
 * (flac, mp3, ogg or wav, at most 25 MB), `response_format=verbose_json` and `timestamp_granularities[]=word`; the answer then
 * holds `words: [{word, start, end}]` (docs.cohere.com/reference/create-audio-transcription). No speaker is named, so the
 * on-device speaker model labels the voices later, like for every transcript without labels.
 */
object CohereStt {
    const val URL = "https://api.cohere.com/v2/audio/transcriptions"

    /** Both give word times. The Arabic fine-tune of July and the first generation give none, so they cannot make caption lines. */
    val MODELS = listOf("cohere-transcribe-2.0", "cohere-transcribe-2.0-nano")

    /** 16 kHz mono 16-bit is 32,000 bytes a second: 12 minutes are about 23 MB, under the 25 MB cap of one request. */
    const val MAX_WINDOW_SEC = 720.0

    /** How far a cut may move to find a quiet moment, so it does not fall inside a word. */
    private const val CUT_SEARCH_SEC = 2.0
    private const val CUT_STEP_SEC = 0.1

    /** The 14 languages of Transcribe 2 (Cohere's model page, Dec 2026). */
    private val LANGUAGES = setOf("en", "fr", "de", "it", "es", "pt", "el", "nl", "pl", "zh", "ja", "ko", "vi", "ar")

    /** Languages written without spaces between words. */
    private val UNSPACED = setOf("zh", "ja")

    /** The `language` field for the app's language code ("auto" when it is not named), or null when Cohere does not cover it. */
    fun language(code: String?): String? {
        val c = code?.trim()?.lowercase().orEmpty()
        if (c.isEmpty() || c == "auto") return "auto"
        return c.substringBefore('-').substringBefore('_').takeIf { it in LANGUAGES }
    }

    fun isArabic(code: String?): Boolean = code?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_') == "ar"

    /** A 404, or a 400/422 that blames the model, moves on to the next model; anything else (a bad key, a limit) does not. */
    fun modelRefused(code: Int, body: String): Boolean =
        code == 404 || ((code == 400 || code == 422) && body.contains("model", ignoreCase = true))

    /**
     * Where to cut [totalSec] of audio into windows of at most [MAX_WINDOW_SEC]: equal windows, each cut moved to the quietest
     * 0.1 s within 2 s of its place. [energy] says how loud the audio is from `fromSec` for `lenSec` seconds. No cut when it fits.
     */
    fun cuts(totalSec: Double, energy: (fromSec: Double, lenSec: Double) -> Double): List<Double> {
        if (totalSec <= MAX_WINDOW_SEC) return emptyList()
        val windows = ceil(totalSec / MAX_WINDOW_SEC).toInt()
        val each = totalSec / windows
        return (1 until windows).map { i ->
            val ideal = each * i
            var best = ideal
            var quietest = Double.MAX_VALUE
            var from = ideal - CUT_SEARCH_SEC
            while (from <= ideal + CUT_SEARCH_SEC) {
                val e = energy(from, CUT_STEP_SEC)
                if (e < quietest) { quietest = e; best = from + CUT_STEP_SEC / 2 }
                from += CUT_STEP_SEC
            }
            best.coerceIn(CUT_STEP_SEC, totalSec - CUT_STEP_SEC)
        }
    }

    class Word(val start: Double, val end: Double, val text: String)

    /** `words` of a verbose_json answer, in time order; an entry with no text or no start is skipped. */
    fun parseWords(json: JSONObject): List<Word> {
        val arr = json.optJSONArray("words") ?: return emptyList()
        val out = ArrayList<Word>(arr.length())
        for (i in 0 until arr.length()) {
            val w = arr.optJSONObject(i) ?: continue
            val text = w.optString("word").ifBlank { w.optString("text") }.trim()
            val start = w.optDouble("start", Double.NaN)
            if (text.isEmpty() || start.isNaN()) continue
            val end = w.optDouble("end", Double.NaN).takeIf { !it.isNaN() && it >= start } ?: (start + 0.3)
            out += Word(start, end, text)
        }
        return out.sortedBy { it.start }
    }

    /** `segments` (start, end, text) when the answer has no words. */
    private fun parseSegments(json: JSONObject): List<SubCue> {
        val arr = json.optJSONArray("segments") ?: return emptyList()
        val out = ArrayList<SubCue>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val text = s.optString("text").trim()
            val start = s.optDouble("start", Double.NaN)
            val end = s.optDouble("end", Double.NaN)
            if (text.isNotEmpty() && !start.isNaN() && !end.isNaN() && end >= start) out += SubCue(out.size, start, maxOf(end, start + 0.3), original = text)
        }
        return out
    }

    /**
     * One answer → caption lines (seconds from the start of the window). Words are preferred; segments are the fallback; text with
     * no times at all cannot make captions, so it is an error and the next speech engine takes the part.
     */
    fun toCues(json: JSONObject, language: String): List<SubCue> {
        val words = parseWords(json)
        if (words.isNotEmpty()) return group(words, language !in UNSPACED)
        val segments = parseSegments(json)
        if (segments.isNotEmpty()) return segments
        if (json.optString("text").isNotBlank()) throw IllegalStateException("Cohere رجّع نص من غير توقيت")
        return emptyList()
    }

    /** Timed words → lines split at a pause over 0.8 s, after a sentence end, at about 6 s or 12 words (the rule of the Gemini speech models). */
    fun group(words: List<Word>, spaced: Boolean = true): List<SubCue> {
        val maxWords = if (spaced) 12 else 28
        val out = ArrayList<SubCue>()
        var buf = ArrayList<Word>()
        fun flush() {
            if (buf.isEmpty()) return
            out += SubCue(out.size, buf.first().start, maxOf(buf.last().end, buf.first().start + 0.3), original = join(buf, spaced))
            buf = ArrayList()
        }
        for (w in words) {
            val last = buf.lastOrNull()
            // A lone punctuation mark belongs to the line before it.
            if (last != null && !isMark(w.text) &&
                (w.start - last.end > 0.8 || w.end - buf.first().start > 6.0 || buf.size >= maxWords || endsSentence(last.text))) flush()
            buf.add(w)
        }
        flush()
        return out
    }

    private fun join(buf: List<Word>, spaced: Boolean): String {
        val sb = StringBuilder()
        for (w in buf) {
            if (sb.isNotEmpty() && spaced && !isMark(w.text)) sb.append(' ')
            sb.append(w.text)
        }
        return sb.toString().trim()
    }

    private fun isMark(text: String) = text.isNotEmpty() && text.none { it.isLetterOrDigit() }

    private fun endsSentence(text: String) = text.trimEnd().lastOrNull()?.let { it in ".?!؟…。！？" } == true
}
