package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue

/**
 * Lightweight local entity scanner run before generating translation notes.
 * Finds recurring proper names and capitalized terms across the whole video (not just the sampled excerpt),
 * so parallel translation batches agree on one spelling from the very first request.
 */
object EntityScanner {
    private val wordRegex = Regex("""\b([A-Z][a-z]{2,}(?:\s+[A-Z][a-z]{2,})?)\b""")
    private val stopWords = setOf(
        "The", "This", "That", "These", "Those", "What", "When", "Where", "Which", "Who", "Why", "How",
        "Yes", "Yeah", "Nope", "Okay", "Well", "Now", "Then", "Here", "There", "Come", "Look", "Wait",
        "Stop", "Please", "Thanks", "Thank", "Sorry", "Hello", "Hey", "Good", "Just", "Like", "Know",
        "Think", "Want", "Need", "Have", "Will", "Would", "Could", "Should", "Don", "Didn", "Can", "Are",
        "You", "Your", "She", "Her", "His", "Him", "They", "Them", "Their", "Our", "But", "And", "For",
        "Not", "All", "One", "Two", "Let", "Got", "Get", "Right", "Sure", "Really", "Maybe", "Actually"
    )

    fun topEntities(cues: List<SubCue>, limit: Int = 25, minCount: Int = 2): List<String> {
        if (cues.isEmpty() || limit <= 0) return emptyList()
        val counts = HashMap<String, Int>()
        for (cue in cues) {
            val text = SubtitleText.oneLine(cue.original).replace(Regex("""\[[^\]]*]"""), " ")
            for (m in wordRegex.findAll(text)) {
                val term = m.groupValues[1].trim()
                if (term in stopWords) continue
                // Skip single-word hits that only ever look like normal sentence starts when preceded by nothing/punctuation.
                val firstWord = term.substringBefore(' ')
                if (!term.contains(' ') && firstWord in stopWords) continue
                counts.merge(term, 1, Int::plus)
            }
        }
        return counts.entries
            .filter { it.value >= minCount }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key }
    }
}
