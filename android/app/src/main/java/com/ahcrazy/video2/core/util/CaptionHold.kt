package com.ahcrazy.video2.core.util

import kotlin.math.max

/**
 * How long a caption should stay on the screen. A translation is often longer than the sentence it translates, and a cue
 * timed for the speech can be gone before it can be read (the quality score counts these as unreadably fast). The player
 * keeps such a caption a little longer, only into silence: it never covers the next cue and never changes the saved
 * timing, which the dub still uses.
 */
object CaptionHold {
    /** A comfortable reading speed for a subtitle, in characters per second. */
    const val READ_CPS = 15.0
    /** A caption is never shorter than this on the screen, if there is room. */
    const val MIN_SHOWN_SEC = 1.0
    /** Never kept longer than this beyond its cue. */
    const val MAX_EXTRA_SEC = 2.5
    /** A pause kept between a held caption and the next cue. */
    const val GAP_SEC = 0.08

    /** Seconds to keep [text] after its cue of [cueSec] seconds ends (0 when the cue was long enough to read it). */
    fun extraSec(text: String, cueSec: Double): Double {
        val chars = text.trim().length
        if (chars == 0) return 0.0
        val needed = max(MIN_SHOWN_SEC, chars / READ_CPS)
        return (needed - cueSec.coerceAtLeast(0.0)).coerceIn(0.0, MAX_EXTRA_SEC)
    }

    /** The last moment [text] of a cue ending at [endSec] stays up, with the next cue starting at [nextStartSec] (or null). */
    fun holdUntil(text: String, startSec: Double, endSec: Double, nextStartSec: Double?): Double {
        val wanted = endSec + extraSec(text, endSec - startSec)
        return if (nextStartSec == null) wanted else minOf(wanted, max(endSec, nextStartSec - GAP_SEC))
    }
}
