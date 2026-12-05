package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.TranslationPrompts
import com.ahcrazy.video2.core.util.TranslationReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchSizeTest {
    @Test fun geminiGetsBiggerTranslationBatchesAndOthersKeepTheSmallOnes() {
        assertEquals(TranslationPrompts.GEMINI_BATCH_LINES, TranslationPrompts.batchLines(true))
        assertEquals(TranslationPrompts.BATCH_LINES, TranslationPrompts.batchLines(false))
        assertTrue(TranslationPrompts.GEMINI_BATCH_LINES > TranslationPrompts.BATCH_LINES)
        assertTrue(TranslationReview.GEMINI_BATCH > TranslationReview.BATCH)
    }
}
