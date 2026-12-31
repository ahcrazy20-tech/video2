package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.Glossary
import com.ahcrazy.video2.core.util.SceneReviewRules
import com.ahcrazy.video2.core.util.SceneReviewRules.Reason
import org.junit.Assert.*
import org.junit.Test

class SceneReviewRulesTest {
    @Test fun identifiesOnlyAdvisoryRisksAndDoesNotMutateSourceOrTranslation() {
        val cues = listOf(
            SubCue(0, 0.0, 4.0, "The order is 120 units.", "الطلب ١٢٠ وحدة."),
            SubCue(1, 4.0, 8.0, "The order is 130 units.", "الطلب ١٢٠ وحدة."),
            SubCue(2, 8.0, 12.0, "Meet Layla tomorrow.", "قابل ليلى غدا."),
            SubCue(3, 12.0, 16.0, "Meet Layla today.", "قابل نورا اليوم."),
            SubCue(4, 16.0, 20.0, "This is unfinished.", "This is unfinished."),
            SubCue(5, 20.0, 24.0, "انتهينا من العمل.", "انتهينا من العمل."),
            SubCue(6, 24.0, 26.0, "Thank you.", "")
        )
        val original = cues.map { it.copy() }
        val result = SceneReviewRules.inspect(cues, "ar", Glossary.parse("Layla = ليلى"))
        val byPosition = result.selected.associateBy { it.position }
        assertFalse(0 in byPosition)
        assertEquals(setOf(Reason.NUMBER_UNVERIFIED), byPosition.getValue(1).reasons)
        assertFalse(2 in byPosition)
        assertTrue(Reason.GLOSSARY_UNVERIFIED in byPosition.getValue(3).reasons)
        assertEquals("ليلى", byPosition.getValue(3).expectedTerms.single().target)
        assertTrue(Reason.COPIED_SOURCE in byPosition.getValue(4).reasons)
        assertFalse(5 in byPosition)
        assertEquals(setOf(Reason.EMPTY), byPosition.getValue(6).reasons)
        assertEquals(original, cues)
    }

    @Test fun sameSpeakerSameSceneOnlyAndNoGuessingUnknownSpeakers() {
        val cues = listOf(
            SubCue(0, 0.0, 1.0, "Let's get going.", "يلا بينا", speaker = "1"),
            SubCue(1, 1.1, 2.1, "Let's get going.", "هيا بنا", speaker = "1"),
            SubCue(2, 2.2, 3.2, "Let's get going.", "تعالوا نمشي", speaker = "2"),
            SubCue(3, 3.3, 4.3, "Let's get going.", "لنذهب"),
            SubCue(4, 4.4, 5.4, "Let's get going.", "هيا نذهب"),
            SubCue(5, 20.0, 21.0, "Let's get going.", "هيا بنا", speaker = "1")
        )
        val repeated = SceneReviewRules.inspect(cues, "ar").selected.filter { Reason.REPEATED_WORDING in it.reasons }
        assertEquals(listOf(1), repeated.map { it.position })
    }

    @Test fun limitsReviewQuotaAndPicksHighestPriorityWithoutDroppingAnyCue() {
        val cues = (0..29).map { i ->
            SubCue(i, i.toDouble(), i + 0.5, "Very long dialogue number 10",
                if (i == 29) "" else "النص الطويل جدا الذي يمكن ان يستغرق وقتا")
        }
        val report = SceneReviewRules.inspect(cues, "ar", limit = 3)
        assertEquals(30, report.totalFlagged)
        assertEquals(3, report.selected.size)
        assertTrue(report.selected.any { it.position == 29 && Reason.EMPTY in it.reasons })
        assertEquals(report.selected.map { it.position }.sorted(), report.selected.map { it.position })
        assertEquals(30, cues.size)
    }
}
