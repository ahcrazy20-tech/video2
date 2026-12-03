package com.ahcrazy.video2

import com.ahcrazy.video2.data.GeminiTranscriber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscribeModelTest {
    @Test fun wordsFromTranscribeModelBecomeLines() {
        val cues = GeminiTranscriber.wordsToCues(listOf(
            Triple(0.1, 0.4, "Hello"), Triple(0.5, 0.9, "world."), Triple(5.0, 5.4, "Again")))
        assertEquals(2, cues.size)
        assertEquals("Hello world.", cues[0].original)
        assertTrue(cues[1].startSec >= 5.0)
    }
}
