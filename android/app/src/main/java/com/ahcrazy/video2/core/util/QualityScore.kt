package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import kotlin.math.roundToInt

data class QualityReport(val transcription: Int, val translation: Int, val timing: Int, val overall: Int, val worst: List<Int>)

/**
 * Automatic quality score of a finished subtitle track, computed on the phone from the cues alone (no network, no quota).
 * It looks for defects that can be measured: transcription loops and blanks, untranslated or runaway translations, overlapping
 * or unreadably fast cues. It cannot judge whether a translation is idiomatic, so a high score means "no measurable defects".
 */
object QualityScore {
    private const val MAX_CPS = 22.0
    private const val MIN_SECONDS = 0.4
    private val rtl = setOf("ar", "fa", "ur", "he")

    private fun letters(text: String) = text.filter { it.isLetter() }
    private fun latinShare(text: String): Double {
        val l = letters(text)
        return if (l.isEmpty()) 0.0 else l.count { it in 'a'..'z' || it in 'A'..'Z' }.toDouble() / l.length
    }
    private fun score(bad: Int, total: Int) = if (total == 0) 100 else (100 - 200.0 * bad / total).coerceIn(0.0, 100.0).roundToInt()

    fun assess(cues: List<SubCue>, targetLang: String): QualityReport {
        if (cues.isEmpty()) return QualityReport(0, 0, 0, 0, emptyList())
        val badText = mutableSetOf<Int>(); val badTranslation = mutableSetOf<Int>(); val badTiming = mutableSetOf<Int>()
        var run = 1
        cues.forEachIndexed { i, c ->
            val orig = c.original.trim()
            if (orig.isEmpty() || letters(orig).isEmpty()) badText += i
            if (i > 0 && orig.isNotEmpty() && orig.equals(cues[i - 1].original.trim(), ignoreCase = true)) run++ else run = 1
            if (run >= 3) badText += i          // the same line three times in a row: a transcription loop
            if (c.endSec - c.startSec > 15.0) badText += i

            val tr = c.translated.trim()
            if (tr.isEmpty()) badTranslation += i
            else if (letters(orig).length >= 4) {
                val same = tr.equals(orig, ignoreCase = true)
                val stillLatin = targetLang.lowercase().take(2) in rtl && latinShare(tr) > 0.5 && tr.length >= 6
                val ratio = tr.length.toDouble() / orig.length
                if (same || stillLatin || (orig.length >= 12 && (ratio > 4.0 || ratio < 0.2))) badTranslation += i
            }

            val dur = c.endSec - c.startSec
            val shown = tr.ifEmpty { orig }
            if (dur < MIN_SECONDS || (dur > 0 && shown.length / dur > MAX_CPS && shown.length > 12)) badTiming += i
            if (i > 0 && c.startSec < cues[i - 1].endSec - 0.05) badTiming += i
        }
        val t = score(badText.size, cues.size); val m = score(badTranslation.size, cues.size); val g = score(badTiming.size, cues.size)
        val overall = (t * 0.35 + m * 0.4 + g * 0.25).roundToInt()
        val worst = (badText.map { it to 1 } + badTranslation.map { it to 2 } + badTiming.map { it to 1 })
            .groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
            .entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }).take(5).map { it.key }
        return QualityReport(t, m, g, overall, worst)
    }
}
