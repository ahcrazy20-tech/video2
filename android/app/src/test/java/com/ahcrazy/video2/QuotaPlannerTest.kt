package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.SpeakerDemand
import com.ahcrazy.video2.core.dubbing.planBackupSpeakers
import org.junit.Assert.*
import org.junit.Test

class QuotaPlannerTest {
    private val demands = listOf(SpeakerDemand(1, 900, 5), SpeakerDemand(2, 500, 4), SpeakerDemand(3, 50, 2))
    private val cost = mapOf(1 to 5, 2 to 4, 3 to 2)
    private fun requests(set: Set<Int>) = set.map { cost.getValue(it) }.sum()

    @Test fun everythingFitsMovesNobody() = assertTrue(planBackupSpeakers(demands, 20, ::requests).isEmpty())

    @Test fun smallestSpeakersGoToBackupFirst() {
        assertEquals(setOf(3), planBackupSpeakers(demands, 10, ::requests))
        assertEquals(setOf(2, 3), planBackupSpeakers(demands, 6, ::requests))
    }

    @Test fun mainSpeakerAlwaysKeepsGemini() = assertEquals(setOf(2, 3), planBackupSpeakers(demands, 1, ::requests))

    @Test fun lockedSpeakerIsNeverMoved() {
        val d = listOf(SpeakerDemand(1, 10, 5, locked = true), SpeakerDemand(2, 900, 4))
        assertEquals(setOf(2), planBackupSpeakers(d, 5, { s -> s.map { if (it == 1) 5 else 4 }.sum() }))
    }

    @Test fun noCapacityInfoMeansNoChange() = assertTrue(planBackupSpeakers(demands, 0, ::requests).isEmpty())
}
