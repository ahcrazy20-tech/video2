package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import kotlin.math.abs
import kotlin.math.max

/** What is wrong with a transcript reply ([text]) and the time where it stops being believable ([at], null when nothing can be said). */
data class CoverageProblem(val text: String, val at: Double?)

/**
 * Judges whether a speech-model reply can be the whole part of the audio. A reply that stops early or leaves a long hole
 * is usually a model that gave up (output limit, skipped a stretch), so the part is asked again; but the last part of a
 * film is credits and music, where the speech really stops early. When two replies stop at the same place the model is
 * not giving up there, the audio is, so the second one is accepted instead of asking up to twelve times.
 */
object TranscriptCoverage {
    /** A part shorter than this is not judged (short clips and silence). */
    const val MIN_JUDGED_SEC = 120.0
    /** The lines must reach this share of the part, else the reply looks cut off. */
    const val MIN_COVERED = 0.8
    /** A hole in the middle longer than this looks like a skipped stretch. */
    const val MAX_HOLE_SEC = 150.0

    fun check(cues: List<SubCue>, durationSec: Double): CoverageProblem? {
        if (durationSec < MIN_JUDGED_SEC) return null
        if (cues.isEmpty()) return CoverageProblem("no lines for ${durationSec.toInt()} s of audio", null)
        val covered = cues.last().endSec
        if (covered < durationSec * MIN_COVERED) return CoverageProblem("lines end at ${covered.toInt()} s of ${durationSec.toInt()} s", covered)
        var cursor = 0.0
        var holeStart = 0.0
        var hole = 0.0
        for (c in cues) {
            if (c.startSec - cursor > hole) { hole = c.startSec - cursor; holeStart = cursor }
            cursor = max(cursor, c.endSec)
        }
        return if (hole > MAX_HOLE_SEC) CoverageProblem("no lines for ${hole.toInt()} s in the middle", holeStart) else null
    }

    /** How far apart two replies may stop and still count as the same place: 3% of the part, at least 15 seconds. */
    fun tolerance(durationSec: Double): Double = max(15.0, durationSec * 0.03)

    /** True when an earlier rejected reply stopped (about) where this one does. */
    fun agrees(earlier: List<Double>, at: Double, durationSec: Double): Boolean =
        earlier.any { abs(it - at) <= tolerance(durationSec) }
}
