package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue

/**
 * Splits subtitle cues into translation batches near natural scene or dialogue-turn pauses
 * instead of cutting blindly in the middle of a sentence or rapid exchange.
 */
object SceneBatcher {
    fun batchRanges(
        cues: List<SubCue>,
        targetSize: Int,
        slackBefore: Int = 10,
        slackAfter: Int = 6
    ): List<IntRange> {
        if (cues.isEmpty()) return emptyList()
        val size = targetSize.coerceAtLeast(1)
        if (cues.size <= size + slackAfter) return listOf(cues.indices)
        val out = ArrayList<IntRange>()
        var start = 0
        while (start < cues.size) {
            val ideal = start + size
            if (ideal >= cues.size - 1) {
                out += start until cues.size
                break
            }
            val lo = maxOf(start + 1, ideal - slackBefore)
            val hi = minOf(cues.size - 1, ideal + slackAfter)
            var bestCut = ideal.coerceIn(lo, hi)
            var bestScore = Double.NEGATIVE_INFINITY
            for (cut in lo..hi) {
                val prev = cues[cut - 1]
                val next = cues[cut]
                val gap = (next.startSec - prev.endSec).coerceAtLeast(0.0)
                val speakerChange = if (prev.speaker.isNotBlank() && next.speaker.isNotBlank() && prev.speaker != next.speaker) 0.6 else 0.0
                val sentenceEnd = prev.original.trimEnd().lastOrNull()?.let { it == '.' || it == '?' || it == '!' || it == '؟' } == true
                val punctBonus = if (sentenceEnd) 0.4 else 0.0
                val distancePenalty = kotlin.math.abs(cut - ideal) * 0.03
                val score = gap + speakerChange + punctBonus - distancePenalty
                if (score > bestScore) { bestScore = score; bestCut = cut }
            }
            out += start until bestCut
            start = bestCut
        }
        return out
    }
}
