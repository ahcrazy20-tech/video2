package com.ahcrazy.video2

import com.ahcrazy.video2.data.GeminiTranscriber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscribeModelTest {
    @Test fun wordsFromTranscribeModelBecomeLines() {
        val cues = GeminiTranscriber.wordsToCues(listOf(
            GeminiTranscriber.SpokenWord(0.1, 0.4, "Hello"), GeminiTranscriber.SpokenWord(0.5, 0.9, "world."), GeminiTranscriber.SpokenWord(5.0, 5.4, "Again")))
        assertEquals(2, cues.size)
        assertEquals("Hello world.", cues[0].original)
        assertTrue(cues[1].startSec >= 5.0)
    }

    private val base = listOf("flash-a", "flash-b", GeminiTranscriber.TRANSCRIBE_MODEL)

    @Test fun speechOnlyModelsComeLastWhenThePhoneCannotTellTheSpeakers() {
        assertEquals(listOf("flash-a", "flash-b", GeminiTranscriber.TRANSCRIBE_MODEL_1, GeminiTranscriber.TRANSCRIBE_MODEL),
            GeminiTranscriber.orderModels(base, extraVerified = true, speakersOnDevice = false))
        assertEquals(listOf("flash-a", "flash-b", GeminiTranscriber.TRANSCRIBE_MODEL),
            GeminiTranscriber.orderModels(base, extraVerified = false, speakersOnDevice = false))
    }

    @Test fun speechOnlyModelsGoFirstWhenTheSpeakerModelIsOnThePhone() {
        assertEquals(listOf(GeminiTranscriber.TRANSCRIBE_MODEL_1, GeminiTranscriber.TRANSCRIBE_MODEL, "flash-a", "flash-b"),
            GeminiTranscriber.orderModels(base, extraVerified = true, speakersOnDevice = true))
    }

    @Test fun aNewestModelThatPassedItsCheckAddsItsQuotaAfterTheKnownFlashModels() {
        assertEquals(listOf("flash-a", "flash-b", "gemini-helium", GeminiTranscriber.TRANSCRIBE_MODEL),
            GeminiTranscriber.orderModels(base, extraVerified = false, speakersOnDevice = false, newest = listOf("gemini-helium", "flash-a")))
    }
}
