package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue

/**
 * Lines a translation left in the source language (the model copied them, or answered in Latin letters for an Arabic
 * subtitle). They are found by the same local check as the quality score, and only those lines, with the lines next to
 * them for meaning, are translated again once. Nothing here is a judgement of style: a line is only replaced by one that
 * really is in the target language and keeps the numbers of the source.
 */
object TranslationRepair {
    /** Lines in one request: the broken ones and their neighbours. */
    const val LINES_PER_REQUEST = 40
    /** At most this many requests in a run, so the pass costs a few requests however bad the translation was. */
    const val MAX_REQUESTS = 4
    private const val PAD = 1

    private val arabicScript = setOf("ar", "fa", "ur")

    /** Only targets written in the Arabic script are repaired: for the others a copied line is often a name or a loan word. */
    fun supports(targetLang: String): Boolean = targetLang.lowercase().take(2) in arabicScript

    private fun isArabicLetter(ch: Char) = ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' || ch in '\uFB50'..'\uFDFF' || ch in '\uFE70'..'\uFEFF'

    /** Most letters of [text] are Arabic-script letters (a line of a mixed-language video that is already in the target language). */
    private fun inArabicScript(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        return letters.isNotEmpty() && letters.count(::isArabicLetter).toDouble() / letters.length > 0.5
    }

    /** Positions of the lines that need translating again. A source line already in the target script is not one of them. */
    fun defects(cues: List<SubCue>, targetLang: String): List<Int> {
        if (!supports(targetLang)) return emptyList()
        return cues.indices.filter { i ->
            val c = cues[i]
            c.translated.isNotBlank() && !inArabicScript(c.original) &&
                QualityScore.translationDefect(c.original, c.translated, targetLang)
        }
    }

    /**
     * The requests: each is a sorted list of cue positions (every broken line with the line before and after it), at most
     * [perRequest] positions, at most [maxRequests] requests. Lines that do not fit are left for the next run.
     */
    fun plan(defects: List<Int>, size: Int, perRequest: Int = LINES_PER_REQUEST, maxRequests: Int = MAX_REQUESTS): List<List<Int>> {
        val positions = java.util.TreeSet<Int>()
        for (d in defects) for (p in (d - PAD)..(d + PAD)) if (p in 0 until size) positions += p
        return positions.toList().chunked(perRequest.coerceAtLeast(1)).take(maxRequests.coerceAtLeast(0))
    }

    private fun digits(s: String) = TranslationReview.digits(s)

    /** Whether [repaired] may replace [old]: it is a translation now, and it keeps the numbers of the source (or of the old line). */
    fun accept(source: String, old: String, repaired: String, targetLang: String): Boolean {
        val line = repaired.trim()
        if (line.isEmpty() || line == old.trim()) return false
        if (QualityScore.translationDefect(source, line, targetLang)) return false
        val d = digits(line)
        return d == digits(source) || d == digits(old)
    }

    fun systemNote(target: String): String =
        "\n\nSome lines of an earlier attempt were left untranslated. Translate EVERY numbered line into $target: never copy a line " +
            "in its original language and never answer in Latin letters, except for numbers and names that have no usual spelling in $target."
}
