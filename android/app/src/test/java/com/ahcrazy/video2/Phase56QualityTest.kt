package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubFit
import com.ahcrazy.video2.core.dubbing.DubReview
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.EntityScanner
import com.ahcrazy.video2.core.util.GlossaryEntry
import com.ahcrazy.video2.core.util.TranslationConsistency
import com.ahcrazy.video2.core.util.TranslationPrompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase56QualityTest {
    @Test fun entityScannerFindsRecurringNamesAndIgnoresStopWords() {
        val cues = listOf(
            SubCue(0, 0.0, 2.0, "Hello, Marcus Vance is here."),
            SubCue(1, 2.0, 4.0, "Marcus Vance told Sarah about Cairo."),
            SubCue(2, 4.0, 6.0, "What happened in Cairo?"),
            SubCue(3, 6.0, 8.0, "Sarah left early.")
        )
        val entities = EntityScanner.topEntities(cues, limit = 10, minCount = 2)
        assertTrue(entities.contains("Marcus Vance"))
        assertTrue(entities.contains("Cairo"))
        assertTrue(entities.contains("Sarah"))
        assertTrue("What" !in entities)
        assertTrue(TranslationPrompts.briefSample("Show", cues).contains("Marcus Vance"))
    }

    @Test fun translationConsistencyFlagsGlossaryNegationAndDialectLeaks() {
        val cues = listOf(
            SubCue(0, 0.0, 2.0, "Call Professor now", translated = "كلم الأستاذ دلوقتي"),
            SubCue(1, 2.0, 4.0, "He did not come", translated = "هو جه"),
            SubCue(2, 4.0, 6.0, "Why are you here?", translated = "لماذا أنت هنا؟"),
            SubCue(3, 6.0, 8.0, "Open the door", translated = "افتح الباب")
        )
        val issues = TranslationConsistency.check(
            cues,
            glossary = listOf(GlossaryEntry("Professor", "البروفيسور")),
            egyptianStyle = true
        )
        assertTrue(TranslationConsistency.Issue.GLOSSARY in issues[0].orEmpty())
        assertTrue(TranslationConsistency.Issue.NEGATION in issues[1].orEmpty())
        assertTrue(TranslationConsistency.Issue.DIALECT_LEAK in issues[2].orEmpty())
        assertTrue(issues[3].isNullOrEmpty())
    }

    @Test fun dubReviewRanksFreeFormDirectorDirectionsByKeyword() {
        val styles = mapOf(
            1 to "warm and relaxed smiling while speaking",
            2 to "barely audible hushed whisper in fear",
            3 to "furious and shouting with rage"
        )
        val picked = DubReview.toneCandidates(styles, { 20 }, budget = 2)
        assertEquals(listOf(2, 3), picked)
    }

    @Test fun dubFitIgnoresArabicDiacriticsAndCountsPunctuationPauses() {
        val plain = "مرحبا"
        val vocalized = "مَرْحَبًا"
        assertEquals(DubFit.estimatedSeconds(plain), DubFit.estimatedSeconds(vocalized), 0.001)
        val paused = "مرحبا. كيف حالك؟"
        assertTrue(DubFit.estimatedSeconds(paused) > DubFit.estimatedSeconds("مرحبا كيف حالك"))
    }
}
