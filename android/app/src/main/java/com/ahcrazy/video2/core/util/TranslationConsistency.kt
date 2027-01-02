package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.dubbing.Negation
import com.ahcrazy.video2.core.model.SubCue

/**
 * Free post-translation consistency scanner (no model calls).
 * Flags lines that violate the user's glossary, flip negation polarity, or leak heavy MSA words
 * when colloquial Egyptian Arabic was requested.
 */
object TranslationConsistency {
    enum class Issue { GLOSSARY, NEGATION, DIALECT_LEAK }

    private val heavyMsa = Regex("""(?<!\S)(سوف|لماذا|ماذا|كيف|الآن|يجب أن|لن|لم)(?!\S)""")

    fun check(
        cues: List<SubCue>,
        glossary: List<GlossaryEntry> = emptyList(),
        egyptianStyle: Boolean = false
    ): Map<Int, Set<Issue>> {
        val out = LinkedHashMap<Int, Set<Issue>>()
        for (cue in cues) {
            val src = cue.original.trim()
            val tgt = cue.translated.trim()
            if (src.isEmpty() || tgt.isEmpty()) continue
            val issues = mutableSetOf<Issue>()
            if (glossary.any { g -> g.source.length >= 3 && src.contains(g.source, ignoreCase = true) && !tgt.contains(g.target, ignoreCase = true) }) {
                issues += Issue.GLOSSARY
            }
            if (Negation.says(src) != Negation.says(tgt)) {
                issues += Issue.NEGATION
            }
            if (egyptianStyle && heavyMsa.containsMatchIn(tgt)) {
                issues += Issue.DIALECT_LEAK
            }
            if (issues.isNotEmpty()) out[cue.index] = issues
        }
        return out
    }
}
