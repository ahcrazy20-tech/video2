package com.ahcrazy.video2.data.offline

import com.ahcrazy.video2.core.model.SubCue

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
    const val VERSION = "scene-v1"
    private const val SCENE_GAP = 2.5
    private const val MAX_CONTEXT_CUES = 8
    private const val MAX_CONTEXT_CHARS = 560

    data class Group(val start: Int, val count: Int)

    private fun sceneBreak(a: SubCue, b: SubCue): Boolean =
        !a.endSec.isFinite() || !b.startSec.isFinite() || b.startSec - a.endSec > SCENE_GAP ||
            b.startSec < a.startSec

    private fun knownSpeakerChange(a: SubCue, b: SubCue): Boolean =
        a.speaker.isNotBlank() && b.speaker.isNotBlank() && a.speaker != b.speaker

    /** Preserve the original batch boundary for checkpoint/resume. Each sub-request maps back exactly. */
    fun groups(cues: List<SubCue>, start: Int, count: Int): List<Group> {
        require(start >= 0 && count > 0 && start <= cues.size - count)
        val result = mutableListOf<Group>()
        var from = start
        for (i in start + 1 until start + count) {
            if (sceneBreak(cues[i - 1], cues[i]) || knownSpeakerChange(cues[i - 1], cues[i])) {
                result += Group(from, i - from)
                from = i
            }
        }
        result += Group(from, start + count - from)
        return result
    }

    /** Characters/turns are bounded; do not borrow context across scene breaks.
     * Preserve adjacent speaker dialogue when available without inventing speaker labels. */
    fun background(cues: List<SubCue>, group: Group): SubtitleContext {
        require(group.start >= 0 && group.count > 0 && group.start <= cues.size - group.count)
        fun collect(before: Boolean): List<String> {
            val out = mutableListOf<String>()
            var budget = MAX_CONTEXT_CHARS
            var i = if (before) group.start - 1 else group.start + group.count
            var adjacent = if (before) group.start else group.start + group.count - 1
            while (i in cues.indices && out.size < MAX_CONTEXT_CUES && budget > 0) {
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
        return SubtitleContext(before = collect(true), after = collect(false))
    }
}
