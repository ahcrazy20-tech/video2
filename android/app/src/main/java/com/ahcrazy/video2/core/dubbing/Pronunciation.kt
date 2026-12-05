package com.ahcrazy.video2.core.dubbing

import com.ahcrazy.video2.core.util.Glossary
import com.ahcrazy.video2.core.util.GlossaryEntry

/**
 * The user's own pronunciation list for dubbing: "Hogwarts = هوجوورتس". Only the text sent to the voice changes;
 * saved subtitles are untouched. Applied to every engine (Gemini and the backup voices), whole words only.
 */
object Pronunciation {
    private class Rule(val regex: Regex, val replacement: String)

    @Volatile private var rules: List<Rule> = emptyList()

    /** Replaces the active list from the saved text (one "word = spelling" per line). */
    fun load(text: String) { rules = compile(Glossary.parse(text)) }

    fun count(): Int = rules.size

    fun apply(text: String): String = apply(text, rules)

    private fun apply(text: String, list: List<Rule>): String {
        var out = text
        for (rule in list) out = rule.regex.replace(out, rule.replacement)
        return out
    }

    /** For tests and previews: applies [entries] without touching the active list. */
    fun applyTo(text: String, entries: List<GlossaryEntry>): String = apply(text, compile(entries))

    private fun compile(entries: List<GlossaryEntry>): List<Rule> = entries
        // Longest first so "New York" wins over "York".
        .sortedByDescending { it.source.length }
        .map { Rule(Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it.source) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE),
            Regex.escapeReplacement(it.target)) }
}
