package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.STTProvider
import com.ahcrazy.video2.core.net.CohereStt
import com.ahcrazy.video2.core.net.SttClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CohereSttTest {
    private fun words(vararg w: Triple<String, Double, Double>) = JSONObject().put("words", org.json.JSONArray().apply {
        w.forEach { (t, s, e) -> put(JSONObject().put("word", t).put("start", s).put("end", e)) }
    })

    @Test fun languageFieldFollowsTheAppsCodes() {
        assertEquals("ar", CohereStt.language("ar"))
        assertEquals("ar", CohereStt.language("AR-eg"))
        assertEquals("zh", CohereStt.language("zh-CN"))
        assertEquals("auto", CohereStt.language("auto"))
        assertEquals("auto", CohereStt.language(null))
        assertEquals("auto", CohereStt.language("  "))
        // The app also offers Hindi, Urdu, Turkish, Russian, Persian and Indonesian: Cohere covers none of them.
        for (c in listOf("hi", "ur", "tr", "ru", "fa", "id")) assertNull(c, CohereStt.language(c))
        for (c in listOf("en", "fr", "de", "es", "it")) assertEquals(c, CohereStt.language(c))
    }

    @Test fun arabicIsRecognisedWithRegionSuffix() {
        assertTrue(CohereStt.isArabic("ar"))
        assertTrue(CohereStt.isArabic("ar-EG"))
        assertFalse(CohereStt.isArabic("auto"))
        assertFalse(CohereStt.isArabic(null))
        assertFalse(CohereStt.isArabic("fa"))
    }

    @Test fun shortAudioIsSentWholeAndLongAudioIsCutAtQuietMoments() {
        assertTrue(CohereStt.cuts(700.0) { _, _ -> 1.0 }.isEmpty())
        // 1,500 s needs three windows of about 500 s; the quietest moments near 500 s and 1,000 s are 501.3 s and 998.7 s.
        val quiet = listOf(501.3, 998.7)
        val cuts = CohereStt.cuts(1500.0) { from, _ -> quiet.minOf { abs(from - it) } }
        assertEquals(2, cuts.size)
        assertEquals(501.35, cuts[0], 0.1)
        assertEquals(998.75, cuts[1], 0.1)
        val edges = listOf(0.0) + cuts + 1500.0
        edges.zipWithNext().forEach { (a, b) -> assertTrue("window ${b - a} s", b - a <= CohereStt.MAX_WINDOW_SEC) }
    }

    @Test fun everyWindowStaysUnderTheFileCap() {
        // 16 kHz mono 16-bit: 32,000 bytes a second, plus the 4 s a cut may move, against 25 MB.
        assertTrue((CohereStt.MAX_WINDOW_SEC + 4.0) * 32_000 < 25_000_000)
        for (total in listOf(721.0, 1440.0, 3600.0, 10_800.0)) {
            val edges = listOf(0.0) + CohereStt.cuts(total) { _, _ -> 0.0 } + total
            edges.zipWithNext().forEach { (a, b) -> assertTrue("$total: ${b - a}", b - a <= CohereStt.MAX_WINDOW_SEC + 4.0) }
        }
    }

    @Test fun wordsBecomeLinesAtPausesAndSentenceEnds() {
        val json = words(
            Triple("أهلا", 0.0, 0.4), Triple("يا", 0.5, 0.7), Triple("باشا.", 0.7, 1.1),
            Triple("إزيك", 1.2, 1.6), Triple("النهارده", 1.7, 2.2),
            Triple("طيب", 4.0, 4.3), // a pause of 1.8 s
        )
        val cues = CohereStt.toCues(json, "ar")
        assertEquals(listOf("أهلا يا باشا.", "إزيك النهارده", "طيب"), cues.map { it.original })
        assertEquals(0.0, cues[0].startSec, 0.0001)
        assertEquals(1.1, cues[0].endSec, 0.0001)
        assertEquals(listOf(0, 1, 2), cues.map { it.index })
    }

    @Test fun aLonePunctuationMarkStaysWithTheWordBeforeIt() {
        val cues = CohereStt.toCues(words(Triple("مرحبا", 0.0, 0.5), Triple("،", 0.5, 0.5), Triple("كيفك", 0.6, 1.0)), "ar")
        assertEquals(listOf("مرحبا، كيفك"), cues.map { it.original })
    }

    @Test fun aLongRunWithoutPausesIsCutAtAboutSixSeconds() {
        val ws = (0 until 20).map { Triple("w$it", it * 0.5, it * 0.5 + 0.4) }
        val cues = CohereStt.toCues(words(*ws.toTypedArray()), "en")
        assertTrue(cues.size >= 2)
        cues.forEach { assertTrue("${it.original}: ${it.endSec - it.startSec}", it.endSec - it.startSec <= 6.5) }
        assertEquals(20, cues.sumOf { c -> c.original.split(' ').size })
    }

    @Test fun languagesWrittenWithoutSpacesAreJoinedWithoutThem() {
        val cues = CohereStt.toCues(words(Triple("你", 0.0, 0.2), Triple("好", 0.2, 0.4)), "zh")
        assertEquals(listOf("你好"), cues.map { it.original })
    }

    @Test fun entriesWithoutTextOrStartAreSkippedAndMissingEndIsFilled() {
        val json = JSONObject("""{"words":[{"word":" ","start":0.0,"end":0.1},{"word":"hi"},{"word":"ok","start":2.0}]}""")
        val w = CohereStt.parseWords(json)
        assertEquals(1, w.size)
        assertEquals("ok", w[0].text)
        assertEquals(2.3, w[0].end, 0.0001)
    }

    @Test fun segmentsAreTheFallbackAndTextWithoutTimesIsAnError() {
        val seg = JSONObject("""{"text":"hello there","words":[],"segments":[{"start":1.0,"end":2.5,"text":" hello there "}]}""")
        val cues = CohereStt.toCues(seg, "en")
        assertEquals(listOf("hello there"), cues.map { it.original })
        assertEquals(2.5, cues[0].endSec, 0.0001)
        assertTrue(CohereStt.toCues(JSONObject("""{"text":"","words":[],"segments":[]}"""), "en").isEmpty())
        try {
            CohereStt.toCues(JSONObject("""{"text":"hello there","words":[],"segments":[{}]}"""), "en")
            fail("text without times must not become captions")
        } catch (_: IllegalStateException) { }
    }

    @Test fun onlyAnUnknownModelMovesToTheNextModel() {
        assertTrue(CohereStt.modelRefused(404, "model not found"))
        assertTrue(CohereStt.modelRefused(400, """{"message":"unknown model cohere-transcribe-2.0"}"""))
        assertTrue(CohereStt.modelRefused(422, "Model is not available"))
        assertFalse(CohereStt.modelRefused(400, """{"message":"language is required"}"""))
        assertFalse(CohereStt.modelRefused(401, "invalid api token"))
        assertFalse(CohereStt.modelRefused(429, "model rate limit"))
    }

    @Test fun cohereComesFirstForAnArabicSourceAndLastForTheRest() {
        val all: (String) -> Boolean = { true }
        assertEquals(listOf("cohere", "groq", "deepgram", "assemblyai"), SttClient.order("auto", "ar", all))
        assertEquals(listOf("cohere", "groq", "deepgram", "assemblyai"), SttClient.order("auto", "ar-EG", all))
        assertEquals(listOf("groq", "deepgram", "assemblyai", "cohere"), SttClient.order("auto", "en", all))
        assertEquals(listOf("groq", "deepgram", "assemblyai", "cohere"), SttClient.order("auto", null, all))
        // A choice always goes first, whatever the language.
        assertEquals(listOf("cohere", "groq", "deepgram", "assemblyai"), SttClient.order("cohere", "en", all))
        assertEquals(listOf("groq", "cohere", "deepgram", "assemblyai"), SttClient.order("groq", "ar", all))
        // Without a Cohere key nothing changes for the others; with no key at all the choice is kept to show "key missing".
        assertEquals(listOf("groq", "deepgram"), SttClient.order("auto", "ar") { it != "cohere" && it != "assemblyai" })
        assertEquals(listOf("cohere"), SttClient.order("cohere", "ar") { false })
    }

    @Test fun cohereIsAnEngineTheUserCanPick() {
        assertTrue(STTProvider.COHERE.supportedOnAndroid)
        assertEquals("cohere", STTProvider.COHERE.keyId)
        assertEquals(STTProvider.COHERE, STTProvider.of("cohere"))
    }
}
