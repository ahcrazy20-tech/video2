package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import kotlin.math.abs
import kotlin.math.sqrt

/** The shift that lines the captions up with the sound, and how sure we are (higher is surer). */
data class SyncResult(val offsetMs: Long, val confidence: Double)

/**
 * Finds how far the captions are off by comparing when someone is speaking in the audio with when a caption is on screen.
 * Pure functions on plain arrays so the maths can be tested without a phone. Positive offset = captions must come later
 * (the same sign as the player's timing control).
 */
object SubtitleSync {
    const val FRAME_MS = 100
    private const val MIN_SPEECH_FRAMES = 40
    private const val MIN_CONFIDENCE = 4.0

    /** One flag per [FRAME_MS] of 16 kHz mono audio: louder than the background of this recording means speech. */
    fun speechFrames(pcm: ShortArray, sampleRate: Int = 16_000): BooleanArray {
        val frame = sampleRate * FRAME_MS / 1000
        val count = pcm.size / frame
        if (count == 0) return BooleanArray(0)
        val level = DoubleArray(count) { f ->
            var sum = 0.0
            val from = f * frame
            for (i in from until from + frame) { val v = pcm[i].toDouble(); sum += v * v }
            sqrt(sum / frame)
        }
        val sorted = level.sortedArray()
        val floor = sorted[(count * 0.2).toInt().coerceAtMost(count - 1)]
        val loud = sorted[(count * 0.9).toInt().coerceAtMost(count - 1)]
        // Halfway (on a log-ish scale) between the quiet floor and the loud parts, never below a tiny absolute level.
        val threshold = maxOf(150.0, floor + (loud - floor) * 0.25)
        return BooleanArray(count) { level[it] > threshold }
    }

    fun cueFrames(cues: List<SubCue>, frames: Int): BooleanArray {
        val out = BooleanArray(frames)
        for (cue in cues) {
            val from = (cue.startSec * 1000 / FRAME_MS).toInt().coerceAtLeast(0)
            val to = (cue.endSec * 1000 / FRAME_MS).toInt().coerceAtMost(frames - 1)
            for (i in from..to) if (i in 0 until frames) out[i] = true
        }
        return out
    }

    /** Null when there is too little speech or no shift stands out clearly from the others. */
    fun bestOffset(speech: BooleanArray, cues: List<SubCue>, maxShiftMs: Long = 60_000L): SyncResult? {
        if (speech.count { it } < MIN_SPEECH_FRAMES || cues.isEmpty()) return null
        val maxShift = (maxShiftMs / FRAME_MS).toInt()
        // Captions that can land inside the analysed stretch for some allowed shift.
        val cueActive = cueFrames(cues, speech.size + maxShift + 1)
        val shifts = -maxShift..maxShift
        val scores = DoubleArray(shifts.count())
        for ((k, s) in shifts.withIndex()) {
            var hits = 0
            var misses = 0
            for (f in speech.indices) {
                val c = f - s
                val active = c >= 0 && c < cueActive.size && cueActive[c]
                // Speech under a caption counts for the shift, a caption over silence (or speech with no caption) against it.
                if (speech[f] == active) hits++ else misses++
            }
            scores[k] = (hits - misses).toDouble() / speech.size
        }
        var best = 0
        for (k in scores.indices) if (scores[k] > scores[best]) best = k
        val mean = scores.average()
        val std = sqrt(scores.sumOf { (it - mean) * (it - mean) } / scores.size).coerceAtLeast(1e-6)
        val confidence = (scores[best] - mean) / std
        if (confidence < MIN_CONFIDENCE || abs(scores[best]) < 1e-9) return null
        return SyncResult(shifts.first.toLong().plus(best) * FRAME_MS, confidence)
    }
}
