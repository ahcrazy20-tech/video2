package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.PastLine
import com.ahcrazy.video2.core.util.SeriesLines
import com.ahcrazy.video2.core.util.TranslationContext
import com.ahcrazy.video2.core.util.TranslationPrompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SeriesLinesTest {
    private val past = listOf(PastLine("We have to leave right now", "لازم نمشي دلوقتي حالًا"), PastLine("Good morning boss", "صباح الخير يا باشا"))

    @Test fun similarLinesAreOfferedAndUnrelatedOnesAreNot() {
        val note = TranslationPrompts.similarNote(past, listOf("we have to leave right now!", "What is this place"))
        assertEquals("We have to leave right now = لازم نمشي دلوقتي حالًا", note)
        assertEquals("", TranslationPrompts.similarNote(past, listOf("Completely different words here")))
        assertEquals("", TranslationPrompts.similarNote(emptyList(), listOf("anything at all")))
    }

    @Test fun shortFragmentsAreNotMatched() {
        assertEquals("", TranslationPrompts.similarNote(listOf(PastLine("Yes", "أيوه")), listOf("Yes")))
    }

    @Test fun promptCarriesThePairsAsData() {
        val system = TranslationPrompts.translatorSystem("Arabic", null, TranslationContext(similar = "a b = ج د"))
        assertTrue("a b = ج د" in system && "earlier episodes" in system)
        assertFalse("earlier episodes" in TranslationPrompts.translatorSystem("Arabic", null, TranslationContext()))
    }

    @Test fun memoryKeepsNewestAndSurvivesRestart() {
        val dir = Files.createTempDirectory("lines").toFile()
        val mem = SeriesLines(dir, maxLines = 2)
        mem.remember("Show S01E01.mp4", listOf(
            SubCue(0, 0.0, 1.0, original = "one two three", translated = "واحد"),
            SubCue(1, 1.0, 2.0, original = "four five six", translated = "اربعة"),
            SubCue(2, 2.0, 3.0, original = "seven eight nine", translated = "سبعة"),
            SubCue(3, 3.0, 4.0, original = "no translation yet", translated = "")))
        val back = SeriesLines(dir, maxLines = 2).recall("Show S01E02.mp4")
        assertEquals(listOf("four five six", "seven eight nine"), back.map { it.source })
    }
}
