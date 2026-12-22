package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.MouthSync
import com.ahcrazy.video2.core.util.SpeakerColors
import org.junit.Assert.*
import org.junit.Test

class MouthSyncTest {
    private val s = DUB_SAMPLE_RATE
    @Test fun closeLinesAreLeftAlone() { assertNull(MouthSync.speedFor(2 * s, 2 * s + s / 20, 4 * s)) }
    @Test fun shortVoiceIsSlowedButCapped() {
        assertEquals(0.85f, MouthSync.speedFor(2 * s, 4 * s, 6 * s)!!, 0.001f)
        assertEquals(0.9f, MouthSync.speedFor(18 * s / 10, 2 * s, 6 * s)!!, 0.001f)
    }
    @Test fun longVoiceIsSpedUpButCapped() { assertEquals(1.10f, MouthSync.speedFor(4 * s, 2 * s, 6 * s)!!, 0.001f) }
    @Test fun neverOverflowsTheRoom() { assertNull(MouthSync.speedFor(2 * s, 4 * s, 2 * s)) }
    @Test fun tinyLinesAreLeftAlone() { assertNull(MouthSync.speedFor(s / 4, s, 3 * s)) }

    @Test fun speakersGetStableColoursInOrderOfAppearance() {
        val idx = SpeakerColors.indexOf(listOf("b", "a", "b", "c"))
        assertEquals(mapOf("b" to 0, "a" to 1, "c" to 2), idx)
    }
    @Test fun speakerLookupUsesTheCoveringNote() {
        val notes = listOf(Triple(0.0, 2.0, "a"), Triple(3.0, 5.0, "b"))
        assertEquals("a", SpeakerColors.speakerAt(notes, 1.0))
        assertEquals("b", SpeakerColors.speakerAt(notes, 5.03))
        assertNull(SpeakerColors.speakerAt(notes, 2.5))
    }
}
