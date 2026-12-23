package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.SpeakerDemand
import com.ahcrazy.video2.core.dubbing.needsUpgrade
import com.ahcrazy.video2.core.dubbing.pickUpgradeSpeakers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpgradePlanTest {
    private val perSpeaker = mapOf(1 to 4, 2 to 3, 3 to 5)
    private fun cost(set: Set<Int>): Int = set.fold(0) { sum, s -> sum + perSpeaker.getValue(s) }

    @Test fun mostImportantSpeakersGoFirstWhileQuotaLasts() {
        val demands = listOf(SpeakerDemand(1, 100, 4), SpeakerDemand(2, 300, 3), SpeakerDemand(3, 200, 5))
        assertEquals(setOf(2, 3), pickUpgradeSpeakers(demands, 8, ::cost))
    }

    @Test fun aSpeakerTooBigForTodayIsSkippedSoASmallerOneStillUsesTheQuota() {
        val demands = listOf(SpeakerDemand(3, 500, 5), SpeakerDemand(2, 100, 3))
        assertEquals(setOf(2), pickUpgradeSpeakers(demands, 4, ::cost))
    }

    @Test fun noQuotaOrNothingToAskMeansNoUpgrade() {
        assertTrue(pickUpgradeSpeakers(listOf(SpeakerDemand(1, 10, 4)), 0, ::cost).isEmpty())
        assertTrue(pickUpgradeSpeakers(listOf(SpeakerDemand(1, 10, 0)), 10, ::cost).isEmpty())
    }

    @Test fun onlyFinishedDubsWithBackupSpeakersNeedAnUpgrade() {
        assertTrue(needsUpgrade(setOf(2), true))
        assertFalse(needsUpgrade(emptySet(), true))
        assertFalse(needsUpgrade(setOf(2), false))
    }
}
