package com.ahcrazy.video2.core.dubbing

import kotlin.math.abs
import kotlin.math.sqrt

/** What the dubbing director found wrong with one spoken line. */
internal enum class DubFlag(val redo: Boolean) {
    /** Nothing audible. */ SILENT(true),
    /** Far shorter than the text needs: the voice dropped words or stopped early. */ TOO_SHORT(true),
    /** The audio ends while the voice is still sounding: the line was cut off. */ CUT_OFF(true),
    /** Heavily distorted. */ CLIPPED(true),
    /** Needs a big speed-up to fit its slot. Redoing gives the same text, so this is only reported. */ TOO_FAST(false),
}

/**
 * The dubbing director's ear: looks at the finished audio of a line (no network, no quota) and flags real defects.
 * [allowedSeconds] is the slot the line has; [text] is what should have been said.
 */
internal object DubReview {
    private const val SILENCE = 300          // |sample| below this counts as quiet (of 32767)
    private const val TOO_FAST_RATIO = 1.7
    private const val SHORT_RATIO = 0.35

    fun assess(samples: ShortArray, rate: Int, text: String, allowedSeconds: Double): Set<DubFlag> {
        if (samples.isEmpty() || rate <= 0) return setOf(DubFlag.SILENT)
        val first = samples.indexOfFirst { abs(it.toInt()) > SILENCE }
        if (first < 0) return setOf(DubFlag.SILENT)
        val last = samples.indexOfLast { abs(it.toInt()) > SILENCE }
        val speech = samples.copyOfRange(first, last + 1)
        val seconds = speech.size.toDouble() / rate
        var sumSq = 0.0
        var clipped = 0
        for (s in speech) { sumSq += s.toDouble() * s; if (abs(s.toInt()) >= 32000) clipped++ }
        val rms = sqrt(sumSq / speech.size)
        val flags = mutableSetOf<DubFlag>()
        val expected = DubFit.estimatedSeconds(text)
        if (expected >= 1.0 && seconds < expected * SHORT_RATIO) flags += DubFlag.TOO_SHORT
        // Cut off: the clip stops while its last 60 ms is still about as loud as the line itself (a natural end fades out
        // and trails into silence, which the trimmed trailing quiet shows as well).
        val tailQuiet = samples.size - 1 - last
        val tailLen = (rate * 0.06).toInt().coerceAtMost(speech.size)
        if (tailLen > 0 && tailQuiet < rate * 0.02) {
            var t = 0.0
            for (i in speech.size - tailLen until speech.size) t += speech[i].toDouble() * speech[i]
            if (sqrt(t / tailLen) > rms * 0.6 && seconds > 0.6) flags += DubFlag.CUT_OFF
        }
        if (clipped * 100 > speech.size) flags += DubFlag.CLIPPED
        if (allowedSeconds > 0 && seconds / allowedSeconds > TOO_FAST_RATIO) flags += DubFlag.TOO_FAST
        return flags
    }

    /** Which flagged lines to redo: those with a fixable defect, worst first (shortest/silent), at most [budget]. */
    fun pickRedo(flags: Map<Int, Set<DubFlag>>, budget: Int): List<Int> = flags.filter { (_, f) -> f.any { it.redo } }
        .entries.sortedBy { (_, f) -> f.minOf { it.ordinal } }.take(budget.coerceAtLeast(0)).map { it.key }

    /** Keywords ordered by how hard and noticeable the delivery is when flat; earlier = judged first. */
    private val toneKeywords = listOf(
        listOf("whisper", "hushed", "murmur"),
        listOf("angry", "furious", "rage", "shout", "yell", "scream"),
        listOf("sob", "cry", "tears", "choked"),
        listOf("excited", "thrilled", "panic", "urgent", "brisk"),
        listOf("sad", "subdued", "grief", "heartbroken", "somber"),
        listOf("anxious", "hesitant", "nervous", "afraid", "scared", "fear", "tense"),
        listOf("surprised", "shocked", "gasp", "disbelief"),
        listOf("sarcastic", "dry", "mocking", "ironic"),
        listOf("cheerful", "smiling", "warm", "happy", "laugh")
    )

    private fun tonePriority(style: String): Int {
        val lower = style.lowercase()
        toneKeywords.forEachIndexed { rank, words ->
            if (words.any { lower.contains(it) }) return rank
        }
        return toneKeywords.size
    }

    /**
     * The few lines worth a tone check (it costs a request): lines with a non-neutral delivery, hardest tones first,
     * longer lines first within a tone, at most [budget].
     */
    fun toneCandidates(styles: Map<Int, String>, textLength: (Int) -> Int, budget: Int): List<Int> =
        styles.filter { (_, style) -> style.isNotBlank() }
            .entries.sortedWith(compareBy<Map.Entry<Int, String>> { e -> tonePriority(e.value) }
                .thenByDescending { textLength(it.key) })
            .take(budget.coerceAtLeast(0)).map { it.key }

    /** A line is redone for tone only when the judge is clearly unhappy. */
    fun toneNeedsRedo(score: Int?): Boolean = score != null && score <= 2
}
