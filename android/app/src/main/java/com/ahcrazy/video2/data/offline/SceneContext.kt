package com.ahcrazy.video2.data.offline

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.GlossaryEntry
import com.ahcrazy.video2.core.util.KnownSpeaker
import java.util.Locale

/**
 * Scene-aware source context for experimental Hy-MT3. The source cue list is never changed:
 * every subtitle keeps its original index, timestamps, speaker and output slot.
 *
 * We split a translation batch only at a genuine pause or an explicit speaker change.
 * Incomplete adjacent fragments of the same sentence stay in one marked translation request
 * rather than being translated separately; the existing delimiter validator still demands
 * one output per cue. Adjacent dialogue remains available as background, not as output.
 */
internal object SceneContext {
    const val VERSION = "scene-v3"
    private const val SCENE_GAP = 2.5
    const val LOOKAHEAD = 8
    private const val MAX_CONTEXT_CUES = LOOKAHEAD
    private const val MAX_CONTEXT_CHARS = 560

    data class Group(val start: Int, val count: Int)

    private fun sceneBreak(a: SubCue, b: SubCue): Boolean =
        !a.endSec.isFinite() || !b.startSec.isFinite() || b.startSec - a.endSec > SCENE_GAP ||
            b.startSec < a.startSec

    /** Preserve the original batch boundary for checkpoint/resume. Each sub-request maps back exactly. */
    fun groups(cues: List<SubCue>, start: Int, count: Int): List<Group> {
        require(start >= 0 && count > 0 && start <= cues.size - count)
        val result = mutableListOf<Group>()
        var from = start
        var lastKnown = KnownSpeaker.label(cues[start].speaker)
        for (i in start + 1 until start + count) {
            val nextKnown = KnownSpeaker.label(cues[i].speaker)
            if (sceneBreak(cues[i - 1], cues[i]) || (lastKnown != null && nextKnown != null && lastKnown != nextKnown)) {
                result += Group(from, i - from)
                from = i
                lastKnown = null
            }
            if (nextKnown != null) lastKnown = nextKnown
        }
        result += Group(from, start + count - from)
        return result
    }

    /** Characters/turns are bounded; do not borrow context across scene breaks.
     * Preserve adjacent speaker dialogue when available without inventing speaker labels. */
    fun background(cues: List<SubCue>, group: Group, translatedPrefix: List<SubCue> = emptyList(),
                   glossary: List<GlossaryEntry> = emptyList(), egyptian: Boolean = false): SubtitleContext {
        require(group.start >= 0 && group.count > 0 && group.start <= cues.size - group.count)
        fun collect(before: Boolean): List<String> {
            val out = mutableListOf<String>()
            var budget = MAX_CONTEXT_CHARS
            var inspected = 0
            var i = if (before) group.start - 1 else group.start + group.count
            var adjacent = if (before) group.start else group.start + group.count - 1
            while (i in cues.indices && inspected < MAX_CONTEXT_CUES && budget > 0) {
                inspected++
                val left = if (before) cues[i] else cues[adjacent]
                val right = if (before) cues[adjacent] else cues[i]
                if (sceneBreak(left, right)) break
                val text = cues[i].original.trim()
                // Keep only complete source cues in the background. Never truncate a term midway.
                if (text.length > budget) break
                if (text.isNotBlank()) {
                    out += text
                    budget -= text.length + 1
                }
                adjacent = i
                i += if (before) -1 else 1
            }
            return if (before) out.asReversed() else out
        }
        return SubtitleContext(before = collect(true), after = collect(false), completeSceneCues = true,
            hints = hints(cues, group, translatedPrefix, glossary), egyptian = egyptian)
    }

    /** Only user-approved terms and exact previous utterances by a known speaker in this scene.
     * Background is advisory, never an additional source cue. No inferred gender/identity.
     */
    private fun hints(cues: List<SubCue>, group: Group, translatedPrefix: List<SubCue>,
                      glossary: List<GlossaryEntry>): List<String> {
        val current = cues.subList(group.start, group.start + group.count)
        // Avoid adding delimiters or control tokens into background data.
        fun clean(value: String) = value.replace(SUBTITLE_DELIMITER, " ")
            .replace(Regex("[\\[\\]<>\\r\\n]"), " ").replace(Regex("\\s+"), " ").trim()
        fun normalized(value: String) = clean(value).lowercase(Locale.ROOT)
        val input = current.joinToString(" ") { normalized(it.original) }
        var budget = 260
        val result = mutableListOf<String>()
        fun add(label: String, value: String) {
            val text = "$label: $value"
            if (value.isNotBlank() && text.length + 1 <= budget) {
                result += text
                budget -= text.length + 1
            }
        }
        for (term in glossary.take(80)) {
            val source = normalized(term.source)
            val target = clean(term.target)
            if (source.isBlank() || target.isBlank()) continue
            val boundary = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(source) + "(?![\\p{L}\\p{N}])")
            if (boundary.containsMatchIn(input)) add("Term", clean(term.source) + " = " + target)
        }
        // Label only known speakers actually attached to the input. No label for a mixed/unknown group.
        val known = current.firstOrNull()?.speaker?.let(KnownSpeaker::label)
        if (known != null && current.all { KnownSpeaker.label(it.speaker) == known }) {
            add("Known speaker label", clean(known).take(40))
        }
        val previousByIndex = translatedPrefix.takeLast(LOOKAHEAD).associateBy { it.index }
        val past = mutableListOf<SubCue>()
        for (i in (group.start - 1) downTo (group.start - LOOKAHEAD).coerceAtLeast(0)) {
            if (sceneBreak(cues[i], cues[i + 1])) break
            previousByIndex[cues[i].index]?.takeIf { it.original == cues[i].original && it.translated.isNotBlank() }?.let(past::add)
        }
        for (cue in current) {
            val speaker = KnownSpeaker.label(cue.speaker) ?: continue
            if (normalized(cue.original).length < 8) continue
            val matches = past.filter { KnownSpeaker.label(it.speaker) == speaker && normalized(it.original) == normalized(cue.original) }
                .map { clean(it.translated) }.filter { it.isNotBlank() }.distinct()
            if (matches.size == 1) add("Earlier same-speaker wording", clean(cue.original) + " = " + matches.single())
        }
        return result
    }
}
