package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.SkyDrift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SkyDriftTest {
    @Test fun theSkyDriftsToTheOtherEndAndBack() {
        assertEquals(0f, SkyDrift.at(0), 0f)
        assertEquals(1f, SkyDrift.at(SkyDrift.STEPS / 2), 0f)
        assertEquals(0f, SkyDrift.at(SkyDrift.STEPS), 0f)
        assertEquals(.5f, SkyDrift.at(SkyDrift.STEPS / 4), .001f)
        assertEquals(SkyDrift.at(100), SkyDrift.at(SkyDrift.STEPS - 100), 0f)
    }

    @Test fun noStepIsLargeEnoughToBeSeenAsAJump() {
        for (step in 0..SkyDrift.STEPS) {
            val at = SkyDrift.at(step)
            assertTrue(at in 0f..1f)
            assertTrue("step $step", abs(SkyDrift.at(step + 1) - at) < .01f)
        }
    }
}
