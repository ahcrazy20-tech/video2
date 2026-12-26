package com.ahcrazy.video2.core.util

/**
 * Where the slow drift of the background sky stands, as a function of a step counter. A counter (instead of an endless animation) needs
 * no callback on every refresh of a 120 Hz display between two steps, and it carries on from where it stopped after a pause.
 */
object SkyDrift {
    /** About 15 steps a second: finer steps of such a slow movement cannot be seen. */
    const val STEP_MS = 66L
    private const val HALF = 240

    /** One way and back again (about 32 s); the counter starts over after this many steps. */
    const val STEPS = HALF * 2

    /** 0 at one end of the drift, 1 at the other, easing in and out at both ends. */
    fun at(step: Int): Float {
        val s = step.mod(STEPS)
        val t = (if (s <= HALF) s else STEPS - s) / HALF.toFloat()
        return t * t * (3f - 2f * t)
    }
}
