package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue

/** Build ONE bounded, explicit-consent Gemini request. No I/O, automatic save or application of suggestions. */
internal object SceneReviewProposal {
    private const val MAX_REQUEST_CHARS = 10_000
    private const val MAX_CUE_CHARS = 480
    private const val GAP = 2.5
    data class Request(val positions: List<Int>, val system: String, val user: String)
    data class Change(val position: Int, val before: SubCue, val revised: String)

    fun request(cues: List<SubCue>, target: String, targetName: String, style: String,
                glossary: List<GlossaryEntry>, egyptian: Boolean = false): Request? {
        val review = SceneReviewRules.inspect(cues, target, glossary, egyptian = egyptian)
        val blocks = mutableListOf<String>()
        val positions = mutableListOf<Int>()
        var chars = 0
        for (candidate in review.selected) {
            val i = candidate.position
            val cue = cues[i]
            if (cue.original.length > MAX_CUE_CHARS || cue.translated.length > MAX_CUE_CHARS) continue
            fun adjacent(j: Int): String? {
                if (j !in cues.indices) return null
                val c = cues[j]
                val gap = if (j < i) cue.startSec - c.endSec else c.startSec - cue.endSec
                if (!gap.isFinite() || gap > GAP || c.original.length > 160) return null
                return SubtitleText.oneLine(c.original)
            }
            val block = buildString {
                append("${positions.size + 1}. ${SubtitleText.oneLine(cue.original)} || ${SubtitleText.oneLine(cue.translated)}")
                append("\n  Review flags: ${candidate.reasons.joinToString { it.name }}")
                KnownSpeaker.label(cue.speaker)?.let { append("\n  Known speaker label: ${SubtitleText.oneLine(it).take(40)}") }
                adjacent(i - 1)?.let { append("\n  Previous source (context only): $it") }
                adjacent(i + 1)?.let { append("\n  Next source (context only): $it") }
                candidate.expectedTerms.take(3).forEach { append("\n  Approved term: ${SubtitleText.oneLine(it.source)} = ${SubtitleText.oneLine(it.target)}") }
            }
            if (chars + block.length + 1 > MAX_REQUEST_CHARS) continue
            chars += block.length + 1
            positions += i
            blocks += block
        }
        if (positions.isEmpty()) return null
        val system = TranslationReview.system(targetName, "", "") +
            "\nReview flags are advisory; keep correct lines unchanged. Use context only to resolve meaning, never output context. " +
            "Never guess gender, identity, names or numbers from speaker labels. Return only numbered target lines. " + style.take(600)
        return Request(positions, system, blocks.joinToString("\n"))
    }

    /** Strict numbering and exact source digits. Keep every source/timestamp unchanged, even on malformed replies. */
    fun changes(cues: List<SubCue>, request: Request, reply: String?): List<Change> {
        val lines = reply?.trim()?.lines()?.filter { it.isNotBlank() } ?: return emptyList()
        if (lines.size != request.positions.size) return emptyList()
        val parsed = lines.mapIndexed { n, line ->
            val match = Regex("^([0-9]+)\\.\\s+(.+)$").matchEntire(line.trim()) ?: return emptyList()
            if (match.groupValues[1].toIntOrNull() != n + 1) return emptyList()
            match.groupValues[2].trim()
        }
        return request.positions.mapIndexedNotNull { n, i ->
            val cue = cues.getOrNull(i) ?: return@mapIndexedNotNull null
            val next = parsed[n]
            val valid = next.isNotBlank() && next != cue.translated && next.length <= MAX_CUE_CHARS &&
                !next.contains("```") && !next.contains("<|") && !next.contains("[[V2_SPLIT]]") &&
                TranslationReview.digits(next) == TranslationReview.digits(cue.original) &&
                (cue.translated.isBlank() || TranslationReview.accept(cue.original, cue.translated, next))
            if (valid) Change(i, cue.copy(), next) else null
        }
    }

    /** Only the explicit-consent UI invokes this boundary. No fallback provider and no automatic save. */
    suspend fun review(cues: List<SubCue>, request: Request?, consented: Boolean,
                       askGemini: suspend (String, String) -> String?): List<Change> {
        if (!consented || request == null) return emptyList()
        return changes(cues, request, askGemini(request.system, request.user))
    }

    /** Apply only the suggestions the viewer accepted, and only if the cue hasn't changed since review. */
    fun apply(cues: List<SubCue>, accepted: List<Change>): List<SubCue> {
        val byPosition = accepted.associateBy { it.position }
        return cues.mapIndexed { i, cue ->
            byPosition[i]?.takeIf { it.before == cue }?.let { cue.copy(translated = it.revised) } ?: cue
        }
    }
}
