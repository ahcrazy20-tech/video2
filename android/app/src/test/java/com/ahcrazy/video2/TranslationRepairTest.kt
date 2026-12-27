package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.QualityScore
import com.ahcrazy.video2.core.util.TranslationRepair
import org.junit.Assert.*
import org.junit.Test

class TranslationRepairTest {
    private fun cue(i: Int, o: String, t: String) = SubCue(i, i * 3.0, i * 3.0 + 2.5, o, t)
    private val good = (0 until 10).map { cue(it, "Where are you going now $it", "رايح فين دلوقتي $it") }

    @Test fun aCopiedLineIsFoundInAnArabicTranslation() {
        val cues = good.toMutableList().also { it[4] = it[4].copy(translated = it[4].original) }
        assertEquals(listOf(4), TranslationRepair.defects(cues, "ar"))
    }

    @Test fun latinLettersInAnArabicSubtitleAreFound() {
        val cues = good.toMutableList().also { it[2] = it[2].copy(translated = "Where are you going to") }
        assertEquals(listOf(2), TranslationRepair.defects(cues, "ar"))
    }

    @Test fun aLineThatWasNeverTranslatedIsLeftAlone() {
        val cues = good.toMutableList().also { it[3] = it[3].copy(translated = "") }
        assertTrue(TranslationRepair.defects(cues, "ar").isEmpty())
    }

    @Test fun aSourceLineAlreadyInArabicIsNotRetranslated() {
        val cues = good.toMutableList().also { it[1] = it[1].copy(original = "أنا رايح البيت دلوقتي", translated = "أنا رايح البيت دلوقتي") }
        assertTrue(TranslationRepair.defects(cues, "ar").isEmpty())
    }

    @Test fun otherTargetsAreNotRepaired() {
        val cues = good.map { it.copy(translated = it.original) }
        assertTrue(TranslationRepair.defects(cues, "fr").isEmpty()); assertFalse(TranslationRepair.supports("en"))
        assertTrue(TranslationRepair.supports("ar")); assertTrue(TranslationRepair.supports("fa"))
    }

    @Test fun aCleanTranslationNeedsNothing() = assertTrue(TranslationRepair.defects(good, "ar").isEmpty())

    @Test fun aRequestHasTheBrokenLineAndItsNeighbours() {
        assertEquals(listOf(listOf(3, 4, 5)), TranslationRepair.plan(listOf(4), 10))
        assertEquals(listOf(listOf(0, 1)), TranslationRepair.plan(listOf(0), 10))
        assertEquals(listOf(listOf(8, 9)), TranslationRepair.plan(listOf(9), 10))
        assertEquals(listOf(listOf(0, 1, 2, 3, 4, 5)), TranslationRepair.plan(listOf(1, 4), 10))
    }

    @Test fun theNumberOfRequestsAndLinesIsCapped() {
        val many = (0 until 400 step 4).toList()
        val plan = TranslationRepair.plan(many, 400)
        assertEquals(TranslationRepair.MAX_REQUESTS, plan.size)
        assertTrue(plan.all { it.size <= TranslationRepair.LINES_PER_REQUEST })
        assertTrue(plan.all { it == it.sorted() })
        assertTrue(TranslationRepair.plan(emptyList(), 10).isEmpty())
    }

    @Test fun aGoodReplacementIsAccepted() =
        assertTrue(TranslationRepair.accept("Where are you going now?", "Where are you going now?", "رايح فين دلوقتي؟", "ar"))

    @Test fun aReplacementThatIsStillBrokenIsRefused() {
        assertFalse(TranslationRepair.accept("Where are you going now?", "Where are you going now?", "Where are you going now?", "ar"))
        assertFalse(TranslationRepair.accept("Where are you going now?", "Where are you going now?", "Where are you going to", "ar"))
        assertFalse(TranslationRepair.accept("Where are you going now?", "Where are you going now?", "  ", "ar"))
    }

    @Test fun aReplacementThatChangesTheNumbersIsRefused() {
        assertFalse(TranslationRepair.accept("Meet me at 5 sharp", "Meet me at 5 sharp", "قابلني الساعة 7 بالظبط", "ar"))
        assertTrue(TranslationRepair.accept("Meet me at 5 sharp", "Meet me at 5 sharp", "قابلني الساعة 5 بالظبط", "ar"))
    }

    @Test fun theRepairUsesTheSameJudgementAsTheScore() {
        val line = cue(0, "Where are you going now", "Where are you going now")
        assertTrue(QualityScore.translationDefect(line.original, line.translated, "ar"))
        assertFalse(QualityScore.translationDefect(line.original, "رايح فين دلوقتي", "ar"))
        assertFalse(QualityScore.translationDefect("Hi", "Hi", "ar"))
    }
}
