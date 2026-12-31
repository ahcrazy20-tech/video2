package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import java.text.Normalizer
import java.util.Locale

/** Advisory local review signals, NOT proof of a mistranslation. Never rewrite or upload any cue. */
internal object SceneReviewRules {
    enum class Reason(val priority: Int) {
        EMPTY(5), COPIED_SOURCE(5), SCRIPT_UNCERTAIN(4), NUMBER_UNVERIFIED(3),
        GLOSSARY_UNVERIFIED(3), REPEATED_WORDING(2), DIALECT_REGISTER(2), READING_SPEED(1)
    }

    data class Candidate(val position: Int, val cueIndex: Int, val reasons: Set<Reason>,
                         val expectedTerms: List<GlossaryEntry>) {
        val priority get() = reasons.sumOf { it.priority }
    }

    data class Report(val totalFlagged: Int, val selected: List<Candidate>)

    private const val SCENE_GAP = 2.5
    const val MAX_REVIEW_CUES = 24
    private const val MAX_MEMORY = 512
    private val marks = Regex("\\p{M}+")
    private val space = Regex("\\s+")
    private val formalArabic = Regex("(?<![\\p{L}\\p{N}])(?:سوف|لماذا|ماذا|كيف|أين|الآن|هكذا)(?![\\p{L}\\p{N}])")
    private fun hasArabic(s: String): Boolean = s.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.ARABIC }

    private fun norm(s: String) = space.replace(marks.replace(
        Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT), ""), " ").trim()

    private fun word(term: String) = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(norm(term)) + "(?![\\p{L}\\p{N}])")

    /** Only explicitly supplied glossary terms qualify. No guessed names or gender labels. */
    fun inspect(cues: List<SubCue>, target: String, userGlossary: List<GlossaryEntry> = emptyList(),
                limit: Int = MAX_REVIEW_CUES, egyptian: Boolean = false): Report {
        require(limit in 0..MAX_REVIEW_CUES)
        val glossary = userGlossary.asSequence().filter { norm(it.source).isNotBlank() && norm(it.target).isNotBlank() }
            .filter { target in setOf("ar", "fa", "ur") || !hasArabic(it.target) }
            .take(Glossary.MAX_ENTRIES).map { Triple(it, word(it.source), word(it.target)) }.toList()
        val memory = LinkedHashMap<Pair<String, String>, String>()
        val flagged = ArrayList<Candidate>()
        var prev: SubCue? = null
        for ((position, cue) in cues.withIndex()) {
            val earlier = prev
            if (earlier != null && (!cue.startSec.isFinite() || !earlier.endSec.isFinite() ||
                    cue.startSec - earlier.endSec > SCENE_GAP || cue.startSec < earlier.startSec)) memory.clear()
            prev = cue
            val source = norm(cue.original)
            val translated = norm(cue.translated)
            if (source.isBlank() || source.none { it.isLetterOrDigit() }) continue
            val reasons = linkedSetOf<Reason>()
            val missing = mutableListOf<GlossaryEntry>()
            if (translated.isBlank()) reasons += Reason.EMPTY
            else {
                if (target == "ar" && !hasArabic(source)) {
                    val letters = source.count { it.isLetter() }
                    if (letters >= 8 && source.contains(' ') && translated == source) reasons += Reason.COPIED_SOURCE
                    if (translated.count { it.isLetter() } >= 8 && !hasArabic(translated))
                        reasons += Reason.SCRIPT_UNCERTAIN
                }
                // Formal expressions can be legitimate quotes or register. Flag only an explicitly requested Egyptian style.
                if (egyptian && target == "ar" && formalArabic.containsMatchIn(translated))
                    reasons += Reason.DIALECT_REGISTER
                // Numbers might be correctly spelled in words: this is only a review flag, never an automatic edit.
                val sourceDigits = TranslationReview.digits(cue.original)
                if (sourceDigits.isNotEmpty() && sourceDigits != TranslationReview.digits(cue.translated))
                    reasons += Reason.NUMBER_UNVERIFIED
                for ((term, sourcePattern, targetPattern) in glossary) {
                    if (sourcePattern.containsMatchIn(source) && !targetPattern.containsMatchIn(translated)) {
                        reasons += Reason.GLOSSARY_UNVERIFIED
                        missing += term
                    }
                }
                // An identical utterance by the same explicitly labelled speaker in one scene is a useful
                // consistency hint. Different speakers/scenes can legitimately translate the same phrase differently.
                val speaker = KnownSpeaker.label(cue.speaker)
                if (speaker != null && source.length >= 8 && source.contains(' ')) {
                    val key = speaker to source
                    val past = memory[key]
                    if (past != null && translated != past) reasons += Reason.REPEATED_WORDING
                    if (past == null) {
                        if (memory.size >= MAX_MEMORY) memory.remove(memory.keys.first())
                        memory[key] = translated
                    }
                }
                val duration = cue.endSec - cue.startSec
                if (duration.isFinite() && duration >= 0.25 && translated.length >= 14 && translated.length / duration > 18.0)
                    reasons += Reason.READING_SPEED
            }
            if (reasons.isNotEmpty()) flagged += Candidate(position, cue.index, reasons, missing.toList())
        }
        // Bounded optional review, high-priority items first, then restore chronological order.
        val selected = flagged.sortedWith(compareByDescending<Candidate> { it.priority }.thenBy { it.position })
            .take(limit).sortedBy { it.position }
        return Report(flagged.size, selected)
    }
}
