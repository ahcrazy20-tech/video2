package com.ahcrazy.video2.core.util

data class GlossaryEntry(val source: String, val target: String)

/** The user's own names and terms, one "source = translation" per line (cloud translation only). */
object Glossary {
    const val MAX_ENTRIES = 80
    private const val MAX_TERM = 80
    private val separator = Regex("\\s*(=>|->|→|=)\\s*")

    /** Lines without both sides are ignored; a repeated source keeps the last spelling. */
    fun parse(text: String): List<GlossaryEntry> {
        val entries = LinkedHashMap<String, GlossaryEntry>()
        for (line in text.lines()) {
            val parts = line.trim().split(separator, limit = 2)
            if (parts.size != 2) continue
            val source = parts[0].trim().take(MAX_TERM)
            val target = parts[1].trim().take(MAX_TERM)
            if (source.isNotEmpty() && target.isNotEmpty()) entries[source.lowercase()] = GlossaryEntry(source, target)
        }
        return entries.values.take(MAX_ENTRIES)
    }

    private val rightToLeftTargets = setOf("ar", "fa", "ur")

    /** Entries written for an Arabic-script translation are left out of other target languages. */
    fun forPrompt(text: String, targetCode: String): String = parse(text)
        .filter { targetCode in rightToLeftTargets || it.target.none { c -> c in '؀'..'ۿ' } }
        .joinToString("\n") { "${it.source} = ${it.target}" }
}
