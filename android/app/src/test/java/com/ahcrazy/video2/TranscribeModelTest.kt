package com.ahcrazy.video2

import com.ahcrazy.video2.data.GeminiTranscriber
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscribeModelTest {
    @Test fun wordsFromTranscribeModelBecomeLines() {
        val json = JSONObject("""{"candidates":[{"content":{"parts":[{"audioTranscription":{"speakerLabel":"spk_1","words":[
            {"word":"Hello","startOffset":"0.100s","endOffset":"0.400s"},
            {"word":"world.","startOffset":"0.500s","endOffset":"0.900s"},
            {"word":"Again","startOffset":"5.000s","endOffset":"5.400s"}]}}]}}]}""")
        val words = GeminiTranscriber.parseTranscribeModel(json)
        assertEquals(3, words.size)
        val cues = GeminiTranscriber.wordsToCues(words)
        assertEquals(2, cues.size)
        assertEquals("Hello world.", cues[0].original)
        assertTrue(cues[1].startSec >= 5.0)
    }
}
