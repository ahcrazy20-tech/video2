package com.ahcrazy.video2.core.net

import com.ahcrazy.video2.core.dubbing.isMostlyArabic
import com.ahcrazy.video2.core.util.SubtitleText

/**
 * The same 30 English lines (from research/translation-test-kit.md: pronouns that need the line before, idioms, gender, register)
 * translated by two providers, side by side, so the choice of model rests on what the user reads and not on a guess.
 */
object ModelCompare {
    val SAMPLE = listOf(
        "Did you see him yesterday?", "Yeah. He looked terrible.", "I told Sarah I'd call her back.", "She never did.",
        "That's a wrap, everyone.", "We need to break the ice before the meeting.", "He kicked the bucket last winter.", "You're kidding me.",
        "I'm not saying it's your fault, but...", "...but you could have warned us.", "The bank is closed.",
        "We sat by the river. Then we walked to the bank.", "Take a seat, Doctor.", "Mom, I'm home!", "Honey, where are the keys?",
        "It's not rocket science.", "Cut it out!", "We have to go. Now.", "The patient is stable, but the tests are still pending.",
        "Please fasten your seat belts.", "Shall we begin?", "I can't believe you did that to me.", "He's a bit of a hothead.",
        "Don't worry, I've got your back.", "The server is down again.", "Turn left at the light, then keep going straight.",
        "Is this seat taken?", "We're running out of time.", "I'll be right back.", "Thank you for coming tonight. It means a lot.")

    const val SYSTEM = "Translate each numbered subtitle line into colloquial Egyptian Arabic. The lines are one conversation, so use the lines " +
        "before and after to settle who \"he\" and \"she\" are. Keep the same numbering, exactly one line per number, and add nothing else."

    fun user(): String = SAMPLE.mapIndexed { i, line -> "${i + 1}. $line" }.joinToString("\n")

    /** One provider's result: [lines] is null when it did not answer or its answer could not be matched line by line. */
    data class Side(val provider: String, val model: String?, val seconds: Double, val lines: List<String>?, val failure: String?) {
        /** How many of the lines are mostly Arabic letters (a quick check that it answered in Arabic at all). */
        val arabicLines: Int get() = lines?.count { isMostlyArabic(it) } ?: 0
        val label: String get() = ModelChain.displayName(provider) + (model?.let { " · ${it.substringAfterLast('/')}" } ?: "")
    }

    fun side(provider: String, answer: ProviderAnswer): Side {
        val lines = answer.text?.let { SubtitleText.parseNumbered(it, SAMPLE.size) }
        val why = answer.failure ?: if (answer.text == null) "no answer" else if (lines == null) "the answer could not be matched line by line" else null
        return Side(provider, answer.model, answer.ms / 1000.0, lines, why)
    }

    /** A text report to read or share: a summary line per side, then every English line with both translations under it. */
    fun report(a: Side, b: Side, ar: Boolean): String = buildString {
        for (s in listOf(a, b)) {
            val time = String.format(java.util.Locale.ROOT, "%.1f", s.seconds)
            append(s.label).append(": ")
            if (s.lines == null) append(if (ar) "ما ردّش (${s.failure})" else "no usable answer (${s.failure})")
            else append(if (ar) "$time ثانية، ${s.arabicLines} من ${SAMPLE.size} سطر عربي" else "$time s, ${s.arabicLines} of ${SAMPLE.size} lines in Arabic")
            append('\n')
        }
        append('\n')
        SAMPLE.forEachIndexed { i, en ->
            append(i + 1).append(". ").append(en).append('\n')
            append("   A: ").append(a.lines?.getOrNull(i) ?: "—").append('\n')
            append("   B: ").append(b.lines?.getOrNull(i) ?: "—").append('\n')
        }
    }
}
