package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.dubbing.GeminiReaction
import com.ahcrazy.video2.data.dubbing.SupertonicText
import org.junit.Assert.assertEquals
import org.junit.Test

class SupertonicTextTest {
    @Test fun preservesDialectAndUsesOnlySupportedReactionTags() {
        assertEquals("مِش فِين لِيه إِزَّاي?", SupertonicText.arabicForSpeech("مـش فين ليه إزاي؟"))
        assertEquals("مش فاهم <laugh>", SupertonicText.dialogue("[music] مش فاهم [laughs]").replace(Regex("\\s+"), " "))
        assertEquals("", SupertonicText.dialogue("[موسيقى]"))
        assertEquals("مَش", SupertonicText.arabicForSpeech("مَش"))
    }

    @Test fun textIsWrappedAndVoicesFollowGender() {
        assertEquals("<en>hello - you.</en>", SupertonicText.prepare("  hello – you ", "en"))
        assertEquals("<na>x.</na>", SupertonicText.prepare("x", "xx"))
        assertEquals("<laugh> hi", SupertonicText.withReaction("hi", GeminiReaction.LAUGH, true))
        assertEquals("hi", SupertonicText.withReaction("hi", GeminiReaction.COUGH, false))
        assertEquals("M2", SupertonicText.voiceName(false, 7, listOf(7, 3)))
        assertEquals("F1", SupertonicText.voiceName(true, 2, listOf(2)))
    }
}
