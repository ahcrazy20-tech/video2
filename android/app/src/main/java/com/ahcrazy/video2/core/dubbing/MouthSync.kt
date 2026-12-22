package com.ahcrazy.video2.core.dubbing

/**
 * Decides how much a spoken line is slowed down or sped up so that it ends where the original actor stops speaking.
 * The change is kept small (a 15% slow-down at most, a 10% speed-up at most) because bigger changes sound unnatural.
 */
internal object MouthSync {
    const val SLOWEST = 0.85f
    const val FASTEST = 1.10f
    private const val MIN_VOICED = DUB_SAMPLE_RATE * 6 / 10 // shorter lines are left alone
    private const val DEAD_BAND = 0.06f

    /** Sonic speed factor (>1 faster) for [spoken] frames to span [voiced] frames, or null when the line is fine as it is. */
    fun speedFor(spoken: Int, voiced: Int, room: Int): Float? {
        if (spoken < MIN_VOICED || voiced < MIN_VOICED) return null
        val wanted = spoken.toFloat() / voiced
        if (wanted > 1f - DEAD_BAND && wanted < 1f + DEAD_BAND) return null
        val speed = wanted.coerceIn(SLOWEST, FASTEST)
        if ((spoken / speed).toInt() > room) return null
        return speed
    }
}
