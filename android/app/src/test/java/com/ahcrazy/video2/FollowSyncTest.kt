package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.FollowSync
import com.ahcrazy.video2.core.util.FollowSync.Move
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowSyncTest {
    @Test fun aSmallGapIsClosedBySpeedNotByAJump() {
        // The dub is 90 ms behind the video: play it a little faster.
        assertEquals(Move.Rate(1.04f), FollowSync.decide(1_000, 1_090, false))
        // 90 ms ahead: a little slower.
        assertEquals(Move.Rate(0.96f), FollowSync.decide(1_090, 1_000, false))
    }

    @Test fun insideTheToleranceNothingChangesAndANudgeEndsOnlyWhenSettled() {
        assertEquals(Move.Keep, FollowSync.decide(1_000, 1_030, false))
        assertEquals(Move.Rate(1.04f), FollowSync.decide(1_000, 1_030, true))
        assertEquals(Move.Keep, FollowSync.decide(1_000, 1_010, true))
    }

    @Test fun aBigGapJumpsAndLandsAheadOfTheVideo() {
        assertEquals(Move.Seek(5_060), FollowSync.decide(4_000, 5_000, false))
        assertEquals(Move.Seek(5_060), FollowSync.decide(6_000, 5_000, true))
    }
}
