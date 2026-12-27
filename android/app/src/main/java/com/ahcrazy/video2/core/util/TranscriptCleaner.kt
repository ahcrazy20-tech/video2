package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue

/** What [TranscriptCleaner] took out of a transcript: whole repeated lines, credit lines no one spoke, repeats inside one line. */
data class CleanReport(val loops: Int = 0, val credits: Int = 0, val inner: Int = 0) {
    val changed: Boolean get() = loops + credits + inner > 0
    fun summary(): String = "$loops repeated lines, $credits credit lines, $inner lines with a phrase repeated inside"
}

/**
 * Speech models invent text when the sound is silence, music or noise: the same sentence over and over ("Thank you." for
 * five minutes), a sentence repeated inside one line, or a subtitle credit that was in their training data
 * ("Subtitles by the Amara.org community", "ترجمة نانسي قنقر"). Left in, each of them is translated and, in a dub, spoken
 * by a voice over a silent scene. These checks are local and free; each removes only what real speech almost never does.
 */
object TranscriptCleaner {
    /** Lines closer than this to the one before are part of the same run (a loop fills the time without a pause). */
    private const val RUN_GAP_SEC = 3.0
    /** The same line this many times in a row is a loop when it has at least [LONG_LETTERS] letters... */
    private const val LONG_RUN = 3
    private const val LONG_LETTERS = 12
    /** ...and when it is shorter ("no", "yes sir") people do repeat it, so only a much longer run counts. */
    private const val SHORT_RUN = 6
    /** A phrase said this many times in a row inside one line is a loop. */
    private const val INNER_REPEATS = 4
    private const val MAX_PERIOD = 12
    private const val CREDIT_MAX_CHARS = 90

    private val credits = listOf("amaraorg", "نانسيقنقر")
    private val creditStarts = listOf("subtitlesby", "subtitledby", "captionsby", "субтитрысделал", "субтитрысоздавал", "字幕由")

    private val diacritics = Regex("[\\u064B-\\u065F\\u0670\\u0640]")

    /** The text reduced to what is said: letters and digits only, lower case, Arabic marks and spelling variants folded. */
    fun key(text: String): String {
        val folded = diacritics.replace(text, "").lowercase()
        val sb = StringBuilder(folded.length)
        for (ch in folded) {
            if (!ch.isLetterOrDigit()) continue
            sb.append(when (ch) { 'أ', 'إ', 'آ' -> 'ا'; 'ى' -> 'ي'; 'ة' -> 'ه'; else -> ch })
        }
        return sb.toString()
    }

    private fun letterCount(key: String) = key.count { it.isLetter() }

    /** A short line that is only a subtitle credit. */
    fun isCredit(text: String): Boolean {
        if (text.length > CREDIT_MAX_CHARS) return false
        val k = key(text)
        return credits.any { k.contains(it) } || creditStarts.any { k.startsWith(it) }
    }

    /**
     * [text] without a phrase (1 to 12 words) said four or more times in a row, or null when it has none. A single word
     * keeps two of its repeats ("no no no no no" is a real way to talk), a longer phrase keeps one.
     */
    fun collapseInner(text: String): String? {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size < INNER_REPEATS) return null
        val keys = words.map { key(it) }
        val out = ArrayList<String>(words.size)
        var changed = false
        var i = 0
        while (i < words.size) {
            var collapsed = false
            for (p in 1..MAX_PERIOD) {
                if (i + p * INNER_REPEATS > words.size) break
                if ((0 until p).all { keys[i + it].isEmpty() }) continue
                var repeats = 1
                while (i + (repeats + 1) * p <= words.size && (0 until p).all { keys[i + it] == keys[i + repeats * p + it] }) repeats++
                if (repeats >= INNER_REPEATS) {
                    val keep = if (p == 1) 2 else 1
                    for (r in 0 until keep) for (w in 0 until p) out += words[i + r * p + w]
                    i += repeats * p
                    changed = true
                    collapsed = true
                    break
                }
            }
            if (!collapsed) { out += words[i]; i++ }
        }
        return if (changed) out.joinToString(" ") else null
    }

    /** [cues] without invented text, in the same order and renumbered; [CleanReport.changed] says whether anything was removed. */
    fun clean(cues: List<SubCue>): Pair<List<SubCue>, CleanReport> {
        // 1) credit lines nobody spoke
        var credit = 0
        val noCredits = cues.filter { c -> if (isCredit(c.original)) { credit++; false } else true }
        // 2) a phrase repeated inside one line
        var inner = 0
        val collapsed = noCredits.map { c ->
            val shorter = collapseInner(c.original)
            if (shorter == null) c else { inner++; c.copy(original = shorter) }
        }
        // 3) the same line again and again, one after the other
        var loops = 0
        val out = ArrayList<SubCue>(collapsed.size)
        var i = 0
        while (i < collapsed.size) {
            val k = key(collapsed[i].original)
            var j = i + 1
            if (k.isNotEmpty()) {
                while (j < collapsed.size && key(collapsed[j].original) == k && collapsed[j].startSec - collapsed[j - 1].endSec <= RUN_GAP_SEC) j++
            }
            val run = j - i
            val threshold = if (letterCount(k) >= LONG_LETTERS) LONG_RUN else SHORT_RUN
            if (run >= threshold) { out += collapsed[i]; loops += run - 1 } else for (n in i until j) out += collapsed[n]
            i = j
        }
        val report = CleanReport(loops, credit, inner)
        return if (report.changed) out.mapIndexed { n, c -> c.copy(index = n) } to report else cues to report
    }
}
