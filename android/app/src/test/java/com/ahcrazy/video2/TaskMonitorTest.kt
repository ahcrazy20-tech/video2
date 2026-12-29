package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.*
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.data.*
import org.junit.Assert.*
import org.junit.Test

class TaskMonitorTest {
    private val job = TranslationJob("test", "id", "clip", phase = TranslationPhase.TRANSLATING)

    @Test fun neverRecoverRunningStoppedOrFinalizingJobs() {
        assertFalse(job.canRecover(true, 0))
        assertFalse(job.canRecover(false, 3))
        assertTrue(job.canRecover(false, 2))
        assertFalse(job.copy(mode = TranslationMode.ON_DEVICE).canRecover(false, 0))
        for (phase in listOf(TranslationPhase.CANCELLED, TranslationPhase.FAILED, TranslationPhase.DONE,
            TranslationPhase.PAUSED, TranslationPhase.SAVING)) {
            assertFalse(job.copy(phase = phase).canRecover(false, 0))
        }
    }

    @Test fun identifiesStageWithoutUsingTranslatedText() {
        assertEquals(UsageStage.TRANSCRIBE, job.copy(phase = TranslationPhase.TRANSCRIBING).usageStage())
        assertEquals(UsageStage.TRANSLATE, job.copy(progress = .8).usageStage())
        assertEquals(UsageStage.REVIEW, job.copy(progress = .96).usageStage())
        assertNull(job.copy(phase = TranslationPhase.DONE).usageStage())
    }

    @Test fun countdownDoesNotShowNegativeTimeOrInventAnActiveModel() {
        assertEquals("00:00", taskTime(-1))
        assertEquals("35:00", taskTime(2100))
        val pacing = GeminiTranslateEvent.Waiting(5, 1, 2, "modelA", false, TaskWait.PACING)
        assertTrue(pacing.description(false).contains("spacing"))
        assertTrue(pacing.description(true).contains("5 ثانية"))
        assertFalse(pacing.copy(reason = TaskWait.PARKED).description(false).contains("modelA"))
    }
}
