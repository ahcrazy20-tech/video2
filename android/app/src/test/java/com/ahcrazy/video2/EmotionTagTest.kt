package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.TranslationContext
import com.ahcrazy.video2.core.util.TranslationPrompts
import com.ahcrazy.video2.data.AppSettings
import com.ahcrazy.video2.data.EmotionTagger
import com.ahcrazy.video2.data.TextAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmotionTagTest {
    @Test fun rawTagsAreReadAndStripped() {
        val h = EmotionTagger.parse("<|ar|><|SAD|><|Speech|><|withitn|>مش قادر أكمل")
        assertEquals("SAD", h.emotion)
        assertEquals("Speech", h.event)
        assertEquals("sad", h.tone)
        assertEquals("مش قادر أكمل", h.clean)
    }

    @Test fun emojiFormIsUnderstoodToo() {
        assertEquals("angry", EmotionTagger.parse("لا خلاص 😡").tone)
        assertEquals("Laughter", EmotionTagger.parse("😀hello").event)
    }

    @Test fun plainTextMeansNoEmotion() {
        val h = EmotionTagger.parse("just text")
        assertNull(h.emotion)
        assertEquals("", h.tone)
    }

    @Test fun neutralAndDisgustedGiveNoTone() {
        assertEquals("", EmotionTagger.parse("<|NEUTRAL|>x").tone)
        assertEquals("", EmotionTagger.parse("<|DISGUSTED|>x").tone)
        assertEquals("afraid", EmotionTagger.parse("<|FEARFUL|>x").tone)
    }

    @Test fun toneNoteUsesBatchNumbers() {
        val cues = listOf(SubCue(1, 0.0, 1.0, "a"), SubCue(2, 1.0, 2.0, "b", tone = "sad"), SubCue(3, 2.0, 3.0, "c", tone = "angry"))
        assertEquals("2=sad, 3=angry", TranslationPrompts.toneNote(cues))
        assertEquals("", TranslationPrompts.toneNote(cues.take(1)))
        assertTrue(TranslationPrompts.translatorSystem("Arabic", null, TranslationContext(tones = "2=sad")).contains("2=sad"))
    }

    @Test fun heardToneBeatsTheTextGuess() {
        val lines = listOf(SubCue(1, 0.0, 1.0, "hi", tone = "sad"), SubCue(2, 1.0, 2.0, "yo"))
        val out = TextAnalysis.apply("""[{"n":1,"speaker":1,"voice":"male","tone":"happy"},{"n":2,"speaker":2,"voice":"female","tone":"angry"}]""", lines, mutableMapOf())
        assertEquals("sad", out[0].tone)
        assertEquals("angry", out[1].tone)
    }

    @Test fun siliconflowIsAMultiKeyProviderAndNotRetired() {
        assertTrue("siliconflow" in AppSettings.multiKeyProviders)
        assertTrue("siliconflow" !in AppSettings.retiredKeyIds)
        assertTrue(AppSettings.apiKeyRows.any { it.first == "siliconflow" })
    }
}
