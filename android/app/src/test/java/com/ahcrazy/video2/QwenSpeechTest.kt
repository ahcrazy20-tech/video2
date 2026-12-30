package com.ahcrazy.video2

import com.ahcrazy.video2.data.offline.*
import org.junit.Assert.*
import org.junit.Test

class QwenSpeechTest {
    @Test fun explicitLanguageAndModelDependencies() {
        val qwen = OfflineModel.QWEN3_ASR_06
        assertFalse(supportsLocalPair("auto", "ar", qwen, OfflineModel.HYMT_LITE))
        assertTrue(supportsLocalPair("en", "ar", qwen, OfflineModel.HYMT_LITE))
        assertTrue(supportsLocalPair("ar", "en", qwen, OfflineModel.HYMT_LITE))
        assertFalse(supportsSilenceGate("en", qwen))
        assertFalse(qwen.supportsFastSpeech)
        assertFalse(qwen.supportsStreamingSpeech)
        assertEquals(listOf(qwen, OfflineModel.SILERO_VAD, OfflineModel.HYMT_LITE), OfflineModel.pack(qwen, OfflineModel.HYMT_LITE))
    }
    @Test fun spanTimingAndSilence() {
        val pcm = ShortArray(16_000 * 20)
        pcm.fill(1000, 16_000, 16_000 * 17)
        val spans = qwenSpans(pcm, intArrayOf(100, 1700))
        assertEquals(100, spans.first().first)
        assertEquals(1699, spans.last().last)
        assertTrue(spans.all { it.count() <= 800 })
        assertEquals(1600, spans.sumOf { it.count() })
        assertTrue(qwenSpans(ShortArray(16_000), intArrayOf()).isEmpty())
    }
    @Test fun detectorMissPreservesNonSilentAudio() {
        assertEquals(listOf(0 until 100), qwenSpans(ShortArray(16_000) { 400 }, intArrayOf()))
    }
    @Test(expected = IllegalArgumentException::class) fun malformedDetectorBoundsFail() {
        qwenSpans(ShortArray(16_000), intArrayOf(0, 101))
    }
}
