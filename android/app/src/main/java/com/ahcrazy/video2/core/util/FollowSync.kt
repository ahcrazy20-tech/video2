package com.ahcrazy.video2.core.util

import kotlin.math.abs

/**
 * Keeps a second player (the dub track, the separated music) in step with the video. The old rule only jumped when the two were
 * more than 200 ms apart, so the dub could sit 150 ms behind the mouth for a whole film. Now small differences are corrected by
 * playing a few percent faster or slower, and a jump is made only for a big one (it lands a little ahead to cover its own delay).
 * Pure, so it is unit-tested.
 */
object FollowSync {
    sealed interface Move {
        /** Leave it as it is, at the normal speed. */
        data object Keep : Move
        /** Play at [factor] times the normal speed until the next check. */
        data class Rate(val factor: Float) : Move
        /** Jump to this position. */
        data class Seek(val toMs: Long) : Move
    }

    const val JUMP_MS = 150L
    const val NUDGE_MS = 40L
    const val SETTLED_MS = 15L
    /** A seek takes this long to start sounding, so the jump lands this far ahead. */
    const val SEEK_LATENCY_MS = 60L
    const val NUDGE = 0.04f

    /**
     * [followerMs] and [leaderMs] are the two positions; [nudging] says whether the follower is already running at a corrected speed
     * (it keeps doing so until it is within [SETTLED_MS], so it does not flip back and forth around the limit).
     */
    fun decide(followerMs: Long, leaderMs: Long, nudging: Boolean): Move {
        val diff = followerMs - leaderMs // positive: the follower is ahead
        val size = abs(diff)
        return when {
            size > JUMP_MS -> Move.Seek(leaderMs + SEEK_LATENCY_MS)
            size > NUDGE_MS || (nudging && size > SETTLED_MS) -> Move.Rate(if (diff > 0) 1f - NUDGE else 1f + NUDGE)
            else -> Move.Keep
        }
    }
}
