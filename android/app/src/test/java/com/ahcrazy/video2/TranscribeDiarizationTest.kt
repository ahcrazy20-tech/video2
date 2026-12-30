package com.ahcrazy.video2

import com.ahcrazy.video2.data.GeminiTranscriber
import com.ahcrazy.video2.core.model.SubLang
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Speaker labels from gemini-transcribe-1 / gemini-3.5-transcribe (request field and the shape of the answer). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class TranscribeDiarizationTest {
    private fun w(a: Double, b: Double, t: String, who: String = "") = GeminiTranscriber.SpokenWord(a, b, t, who)

    @Test fun aChangeOfVoiceStartsANewLineThatKeepsItsSpeaker() {
        val cues = GeminiTranscriber.wordsToCues(listOf(
            w(0.0, 0.3, "Hello", "Speaker_1"), w(0.35, 0.6, "there", "Speaker_1"),
            w(0.7, 1.0, "Hi", "Speaker_2"), w(1.05, 1.3, "you", "Speaker_2")))
        assertEquals(listOf("Hello there", "Hi you"), cues.map { it.original })
        assertEquals(listOf("Speaker_1", "Speaker_2"), cues.map { it.speaker })
    }

    @Test fun theLabelsOfTheModelBecomeTheNamesTheRestOfTheAppKnows() {
        assertEquals("Speaker_2", GeminiTranscriber.speakerName("spk_2"))
        assertEquals("Speaker_10", GeminiTranscriber.speakerName("SPEAKER 10"))
        assertEquals("", GeminiTranscriber.speakerName(""))
        assertEquals("narrator", GeminiTranscriber.speakerName(" narrator "))
    }

    @Test fun turnsOfTheAnswerCarryTheirSpeakerLabelAndAWordMayOverrideIt() {
        val reply = JSONObject("""{"candidates":[{"content":{"parts":[
            {"audioTranscription":{"speakerLabel":"spk_1","words":[{"word":"Hello","startOffset":"0.100s","endOffset":"0.400s"}]}},
            {"audioTranscription":{"speakerLabel":"spk_2","words":[{"word":"Hi","startOffset":"0.500s","endOffset":"0.800s"},
                {"word":"yes","startOffset":"0.900s","endOffset":"1.200s","speakerLabel":"spk_3"}]}}]}}]}""")
        val words = GeminiTranscriber.parseTranscribeModel(reply)
        assertEquals(listOf("Speaker_1", "Speaker_2", "Speaker_3"), words.map { it.speaker })
        assertEquals(0.1, words[0].start, 0.0001)
        assertEquals(listOf("Hello", "Hi", "yes"), words.map { it.text })
        // Without diarization the answer has no labels and the lines have none.
        val plain = JSONObject("""{"candidates":[{"content":{"parts":[{"audioTranscription":{"words":[{"word":"Hello","startOffset":"0s","endOffset":"1s"}]}}]}}]}""")
        assertEquals("", GeminiTranscriber.parseTranscribeModel(plain).single().speaker)
    }

    @Test fun onlyTheSpeechModelsAskForVoicesAndOnlyWithinTheirLengthLimit() {
        val one = GeminiTranscriber.TRANSCRIBE_MODEL_1
        val three = GeminiTranscriber.TRANSCRIBE_MODEL
        assertTrue(GeminiTranscriber.wantsDiarization(one, 900.0, emptySet()))
        assertFalse("a part over 15 minutes", GeminiTranscriber.wantsDiarization(one, 960.0, emptySet()))
        assertTrue(GeminiTranscriber.wantsDiarization(three, 1500.0, emptySet()))
        assertFalse(GeminiTranscriber.wantsDiarization(three, 2000.0, emptySet()))
        assertFalse("unknown length", GeminiTranscriber.wantsDiarization(one, 0.0, emptySet()))
        assertFalse("flash models give labels by prompt", GeminiTranscriber.wantsDiarization("gemini-3.8-flash", 600.0, emptySet()))
        assertFalse("refused once", GeminiTranscriber.wantsDiarization(one, 600.0, setOf(one)))
    }

    @Test fun explicitlySelectedEnglishRejectsPredominantlyHindiScriptButAutoDoesNot() {
        val hindi = listOf(com.ahcrazy.video2.core.model.SubCue(0, 0.0, 8.0, "लोग अपने रास्ते में आने वाली बाधाओं के बारे में नहीं सोचते और अपने लक्ष्य को देखते हैं।"))
        assertTrue(GeminiTranscriber.wrongScript(hindi, SubLang.EN))
        assertFalse(GeminiTranscriber.wrongScript(hindi, SubLang.AUTO))
        assertFalse(GeminiTranscriber.wrongScript(hindi, SubLang.HI))
        val english = listOf(com.ahcrazy.video2.core.model.SubCue(0, 0.0, 8.0, "They know that they can open and create doors anywhere."))
        assertFalse(GeminiTranscriber.wrongScript(english, SubLang.EN))
        assertTrue(GeminiTranscriber.wrongScript(english, SubLang.AR))
        assertFalse(GeminiTranscriber.wrongScript(hindi.map { it.copy(original = "नमस्ते") }, SubLang.EN))
    }

    @Test fun theRequestCarriesTheDiarizationFieldOnlyWhenAsked() {
        val file = java.io.File.createTempFile("part", ".m4a").apply { writeBytes(byteArrayOf(1, 2, 3)); deleteOnExit() }
        fun sent(diarize: Boolean): String {
            val buf = okio.Buffer()
            GeminiTranscriber.transcribeModelBody(file, SubLang.AUTO, "audio/m4a", diarize).writeTo(buf)
            return buf.readUtf8()
        }
        assertTrue(sent(true).contains("\"diarization\":true"))
        assertTrue(sent(true).contains("\"wordTimestamp\":true"))
        assertFalse(sent(false).contains("diarization"))
        assertTrue(sent(false).contains("\"mode\":\"VERBATIM\""))
    }
}
