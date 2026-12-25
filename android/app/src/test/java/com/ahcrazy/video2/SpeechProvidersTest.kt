package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.KeyStatus
import com.ahcrazy.video2.core.net.KeyTester
import com.ahcrazy.video2.core.net.SttClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpeechProvidersTest {
    @Test fun deepgramUtterancesBecomeCues() {
        val json = JSONObject("""{"results":{"utterances":[
            {"start":0.5,"end":2.25,"transcript":" أهلا بيكم "},{"start":3.0,"end":4.0,"transcript":"hello"}]}}""")
        val cues = SttClient.parseDeepgram(json)
        assertEquals(2, cues.size)
        assertEquals("أهلا بيكم", cues[0].original)
        assertEquals(2.25, cues[0].endSec, 0.0001)
        assertEquals(1, cues[1].index)
    }

    @Test fun deepgramDiarizationNamesTheVoiceOfEveryLine() {
        val json = JSONObject("""{"results":{"utterances":[
            {"start":0.5,"end":2.0,"transcript":"hello","speaker":0},{"start":2.5,"end":4.0,"transcript":"hi there","speaker":1},
            {"start":4.5,"end":5.0,"transcript":"no label"}]}}""")
        assertEquals(listOf("Speaker_1", "Speaker_2", ""), SttClient.parseDeepgram(json).map { it.speaker })
    }

    @Test fun deepgramAsksForDiarizationAndFallsBackOnlyOnABadRequest() {
        val url = SttClient.deepgramUrl("nova-3", "ar", true)
        assertTrue(url, url.startsWith("https://api.deepgram.com/v1/listen?model=nova-3&smart_format=true&utterances=true"))
        assertTrue(url.contains("&diarize=true") && url.endsWith("&language=ar"))
        assertFalse(SttClient.deepgramUrl("nova-3", null, false).contains("diarize"))
        assertTrue(SttClient.deepgramUrl("nova-3", null, true).endsWith("&detect_language=true"))
        assertTrue(SttClient.retryWithoutDiarize(true, "Deepgram HTTP 400: bad request"))
        assertFalse(SttClient.retryWithoutDiarize(false, "Deepgram HTTP 400: bad request"))
        assertFalse(SttClient.retryWithoutDiarize(true, "Deepgram HTTP 401: invalid credentials"))
        assertFalse(SttClient.retryWithoutDiarize(true, null))
    }

    @Test fun deepgramWithoutUtterancesFallsBackToOneCue() {
        val json = JSONObject("""{"results":{"channels":[{"alternatives":[{"transcript":"hi there",
            "words":[{"end":1.0},{"end":2.5}]}]}]}}""")
        val cues = SttClient.parseDeepgram(json)
        assertEquals(1, cues.size)
        assertEquals(2.5, cues[0].endSec, 0.0001)
        assertTrue(SttClient.parseDeepgram(JSONObject("{}")).isEmpty())
    }

    @Test fun assemblySentencesConvertMillisecondsToSeconds() {
        val cues = SttClient.parseAssemblySentences(JSONObject("""{"sentences":[{"text":"One.","start":1500,"end":2500}]}"""))
        assertEquals(1.5, cues[0].startSec, 0.0001)
        assertEquals(2.5, cues[0].endSec, 0.0001)
    }

    @Test fun autoOrderOnlyUsesProvidersWithKeysAndPutsChoiceFirst() {
        val keys = setOf("deepgram", "assemblyai")
        assertEquals(listOf("deepgram", "assemblyai"), SttClient.order("auto") { it in keys })
        assertEquals(listOf("assemblyai", "deepgram"), SttClient.order("assemblyai") { it in keys })
        // No key at all: still try the chosen one so the user sees the "key missing" message.
        assertEquals(listOf("deepgram"), SttClient.order("deepgram") { false })
    }

    @Test fun keyStatusFromHttpCode() {
        assertEquals(KeyStatus.VALID, KeyTester.statusOf(200))
        assertEquals(KeyStatus.INVALID, KeyTester.statusOf(401))
        assertEquals(KeyStatus.INVALID, KeyTester.statusOf(403))
        assertEquals(KeyStatus.RATE_LIMITED, KeyTester.statusOf(429))
        assertEquals(KeyStatus.ERROR, KeyTester.statusOf(500))
    }

    @Test fun onlyRejectedKeysAreRemovable() {
        assertTrue(com.ahcrazy.video2.core.net.KeyTestResult(KeyStatus.INVALID).removable)
        assertFalse(com.ahcrazy.video2.core.net.KeyTestResult(KeyStatus.RATE_LIMITED).removable)
        assertFalse(com.ahcrazy.video2.core.net.KeyTestResult(KeyStatus.ERROR).removable)
        assertFalse(com.ahcrazy.video2.core.net.KeyTestResult(KeyStatus.UNSUPPORTED).removable)
    }

    @Test fun modelListsParseOpenAiAndGeminiShapes() {
        assertEquals(listOf("a/b", "c"), KeyTester.parseModelIds("""{"data":[{"id":"a/b"},{"id":"c"}]}"""))
        assertEquals(listOf("gemini-x"), KeyTester.parseModelIds("""{"models":[{"name":"models/gemini-x"}]}"""))
        assertEquals(listOf("m2"), KeyTester.relevant(listOf("m1", "m2"), listOf("m2", "m9")))
    }
}
