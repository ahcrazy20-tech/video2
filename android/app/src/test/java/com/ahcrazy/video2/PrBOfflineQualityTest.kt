package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.GlossaryEntry
import com.ahcrazy.video2.data.offline.GatedAudio
import com.ahcrazy.video2.data.offline.SpeechResult
import com.ahcrazy.video2.data.offline.SpeechSegment
import com.ahcrazy.video2.data.offline.SubtitleContext
import com.ahcrazy.video2.data.offline.contextForBatch
import com.ahcrazy.video2.data.offline.filterGlossaryForBatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrBOfflineQualityTest {
    @Test fun filterGlossaryForBatchKeepsOnlyMatchingTerms() {
        val entries = listOf(
            GlossaryEntry("Professor", "البروفيسور"),
            GlossaryEntry("Berlin", "برلين"),
            GlossaryEntry("Tokyo", "طوكيو")
        )
        val filtered = filterGlossaryForBatch(entries, listOf("Call the Professor right now", "Where is Tokyo?"))
        assertTrue(filtered.contains("Professor = البروفيسور"))
        assertTrue(filtered.contains("Tokyo = طوكيو"))
        assertFalse(filtered.contains("Berlin"))
    }

    @Test fun subtitleContextFormatsGlossaryAndRollingMemory() {
        val ctx = SubtitleContext(
            before = listOf("Hello"),
            after = listOf("Bye"),
            glossary = "Professor = البروفيسور",
            memory = listOf("Good morning" to "صباح الخير")
        )
        val bg = ctx.background()
        assertTrue(bg.contains("Glossary (use consistently):"))
        assertTrue(bg.contains("Professor = البروفيسور"))
        assertTrue(bg.contains("Recent translations: Good morning => صباح الخير"))
    }

    @Test fun contextForBatchCollectsRecentTranslationsWithinSceneOnly() {
        val cues = listOf(
            SubCue(0, 0.0, 2.0, "Earlier scene"),
            SubCue(1, 12.0, 14.0, "Same scene line 1"),
            SubCue(2, 14.5, 16.5, "Current line about Professor")
        )
        val translated = listOf(
            SubCue(0, 0.0, 2.0, "Earlier scene", translated = "مشهد سابق"),
            SubCue(1, 12.0, 14.0, "Same scene line 1", translated = "سطر نفس المشهد")
        )
        val ctx = contextForBatch(
            cues, start = 2, size = 1,
            glossaryEntries = listOf(GlossaryEntry("Professor", "البروفيسور"), GlossaryEntry("Unused", "غير مستخدم")),
            recentTranslated = translated
        )
        assertEquals(listOf("Same scene line 1" to "سطر نفس المشهد"), ctx.memory)
        assertEquals("Professor = البروفيسور", ctx.glossary)
    }

    @Test fun silenceGateAllowsTinyUntranscribedIslandButRejectsLargeMissedSpan() {
        // Span 0: 2 s (200 cs), Span 1: 0.4 s (40 cs - tiny), packed total = 240 cs
        val gatedSmall = GatedAudio(
            samples = ShortArray(240 * 160),
            removedFrames = 160 * 100,
            spans = listOf(GatedAudio.Span(0, 200, 0), GatedAudio.Span(500, 540, 200))
        )
        val onlyFirst = SpeechResult("en", listOf(SpeechSegment(10, 180, "Hello world")))
        assertNotNull(gatedSmall.restore(onlyFirst))

        // Span 1: 1.0 s (100 cs - substantial), packed total = 300 cs
        val gatedLarge = GatedAudio(
            samples = ShortArray(300 * 160),
            removedFrames = 160 * 100,
            spans = listOf(GatedAudio.Span(0, 200, 0), GatedAudio.Span(500, 600, 200))
        )
        assertNull(gatedLarge.restore(onlyFirst))
    }
}
