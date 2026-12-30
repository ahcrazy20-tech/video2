package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.DubbedInfo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.ui.player.duckRanges
import com.ahcrazy.video2.ui.player.isDubSpeaking
import com.ahcrazy.video2.ui.player.originalVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DubDuckingTest {
    private fun info(partial: Boolean = false, spoken: List<Long> = emptyList()) =
        DubbedInfo("gemini", "scene-cast", "ar", 0L, 10.0, partial, spoken)
    private val cues = listOf(SubCue(1, 1.0, 2.0), SubCue(2, 5.0, 6.5))

    @Test fun savedRangesWinAndTheOriginalIsFullBetweenLines() {
        val ranges = duckRanges(info(spoken = listOf(1_000, 2_000, 5_000, 6_000)), cues)!!
        assertTrue(isDubSpeaking(ranges, 1_500))
        assertTrue(isDubSpeaking(ranges, 950)) // duck slightly before actual speech
        assertFalse(isDubSpeaking(ranges, 3_000)) // gap: music and effects stay up
        assertEquals(0.12f, originalVolume(true, 12), 0.0001f)
        assertEquals(1f, originalVolume(false, 12), 0.0001f)
    }

    @Test fun olderDubsWithoutRangesUseTheCaptionTimes() {
        val ranges = duckRanges(info(), cues)!!
        assertTrue(isDubSpeaking(ranges, 5_500))
        assertFalse(isDubSpeaking(ranges, 3_000))
        assertTrue(isDubSpeaking(ranges, 6_800)) // speech may run a little past its caption
    }

    @Test fun noInformationMeansTheWholeFileIsTreatedAsSpoken() {
        assertNull(duckRanges(info(), emptyList()))
        assertTrue(isDubSpeaking(null, 123))
    }

    @Test fun aPartialDubWithNothingSavedYetKeepsTheOriginalUp() {
        val ranges = duckRanges(info(partial = true), cues)!!
        assertFalse(isDubSpeaking(ranges, 1_500))
    }
}
