package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.ArabicNumbers
import com.ahcrazy.video2.data.dubbing.EgyptianText
import org.junit.Assert.*
import org.junit.Test

class EgyptianTextTest {
    @Test fun egyptianVoiceUsesColloquialNumbersWithoutChangingLegacyNumbers() {
        val result = EgyptianText.prepare("معايا 3 جنيه و 12 كتاب")
        assertTrue(result.contains("تلاتة"))
        assertTrue(result.contains("اتناشر"))
        assertTrue(ArabicNumbers.spell("3 جنيه").contains("ثلاثة"))
        assertFalse(result.contains("ثلاثة"))
    }

    @Test fun keepWordsAndSelectivePronunciationOnly() {
        val original = "مش عارف فين الباب"
        val prepared = EgyptianText.prepare(original)
        assertTrue(prepared.contains("مِش"))
        assertTrue(prepared.contains("فِين"))
        assertTrue(prepared.contains("عارف"))
        assertTrue(prepared.contains("الباب"))
        // Already-written words are not retranslated or dialect guessed.
        assertEquals("لم يذهب أحمد", EgyptianText.prepare("لم يذهب أحمد"))
    }
}
