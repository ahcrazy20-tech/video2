package com.ahcrazy.video2.core.dubbing

/**
 * When a spoken line is longer than its slot, the voice is sped up (pitch kept). Beyond about 1.35x it sounds hurried, and the
 * old limit was 2.05x. Before speeding up that far, the line may start a little earlier than its subtitle, but only inside
 * silence nobody is using (the previous line has ended) and never by more than [MAX_PRE_ROLL_SEC].
 */
internal object FitPolicy {
    /** A speed-up that still sounds natural. */
    const val COMFORT_SPEEDUP = 1.35f
    const val MAX_PRE_ROLL_SEC = 0.35
    /** Silence kept between the end of the previous line and an early start. */
    const val GUARD_SEC = 0.06

    /**
     * Frames the line should start earlier: what is still missing at the comfortable speed-up
     * (spoken length / 1.35 - room it has), limited by the free silence before it and by [MAX_PRE_ROLL_SEC].
     * 0 when the line fits comfortably or nothing is free.
     */
    fun preRoll(spokenFrames: Int, roomFrames: Int, freeBeforeFrames: Long, sampleRate: Int = DUB_SAMPLE_RATE): Int {
        val missing = (spokenFrames / COMFORT_SPEEDUP).toInt() - roomFrames
        if (missing <= 0) return 0
        val cap = (MAX_PRE_ROLL_SEC * sampleRate).toInt()
        return minOf(missing.toLong(), freeBeforeFrames.coerceAtLeast(0L), cap.toLong()).toInt()
    }

    /** Silence before a line that starts at [lineStart] when earlier audio occupies the timeline up to [reservedEnd]. */
    fun freeBefore(lineStart: Long, reservedEnd: Long, sampleRate: Int = DUB_SAMPLE_RATE): Long =
        (lineStart - reservedEnd - (GUARD_SEC * sampleRate).toLong()).coerceAtLeast(0L)
}
