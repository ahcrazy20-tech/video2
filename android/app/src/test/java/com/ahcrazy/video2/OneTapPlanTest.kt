package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.CaptionWait
import com.ahcrazy.video2.core.dubbing.OneTapPlan
import com.ahcrazy.video2.core.model.TranslationPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneTapPlanTest {
    @Test fun aVideoWithoutTranslatedCaptionsOnDiskNeedsTranslation() {
        assertTrue(OneTapPlan.needsTranslation(emptyMap()) { true })
        // Only the original-language captions: the dub speaks the translation, so it is still needed.
        assertTrue(OneTapPlan.needsTranslation(mapOf("orig" to "/x/orig.srt")) { true })
        assertTrue(OneTapPlan.needsTranslation(mapOf("target" to "")) { true })
        // The file was deleted: translate again.
        assertTrue(OneTapPlan.needsTranslation(mapOf("target" to "/x/target.srt")) { false })
        assertFalse(OneTapPlan.needsTranslation(mapOf("orig" to "/x/orig.srt", "target" to "/x/target.srt")) { it.endsWith("target.srt") })
    }

    @Test fun theTranslationIsWrittenInTheDialectOfTheVoices() {
        assertEquals("egyptian", OneTapPlan.arabicStyleId(true))
        assertEquals("msa", OneTapPlan.arabicStyleId(false))
    }

    @Test fun theDubWaitsOnlyWhileTheTranslationIsWorking() {
        assertEquals(CaptionWait.READY, OneTapPlan.wait(TranslationPhase.DONE))
        listOf(TranslationPhase.QUEUED, TranslationPhase.PREPARING, TranslationPhase.EXTRACTING, TranslationPhase.TRANSCRIBING,
            TranslationPhase.REFINING, TranslationPhase.TRANSLATING, TranslationPhase.SAVING).forEach {
            assertEquals(it.name, CaptionWait.KEEP_WAITING, OneTapPlan.wait(it))
        }
        listOf(null, TranslationPhase.PAUSED, TranslationPhase.FAILED, TranslationPhase.CANCELLED).forEach {
            assertEquals(it.toString(), CaptionWait.STOPPED, OneTapPlan.wait(it))
        }
    }
}
