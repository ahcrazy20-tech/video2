package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.LiveReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The check that a conversation model really read the dub line instead of answering it. */
class LiveReadingTest {
    private val line = "إنت رايح فين دلوقتي؟ استناني خمس دقايق وهاجي معاك."

    @Test fun theSameWordsSpelledAnotherWayAreTheLine() {
        assertTrue(LiveReading.matches(line, line))
        assertTrue(LiveReading.matches(line, "انت رايح فين دلوقتى استنانى خمس دقائق و هاجي معاك"))
        assertTrue(LiveReading.matches("هات 3 كوبايات", "هات تلاتة كوبايات"))
        assertTrue(LiveReading.matches("<i>I'll wait for you outside.</i>", "I'll wait for you outside"))
    }

    @Test fun anAnswerATranslationOrExtraTalkIsNotTheLine() {
        assertFalse(LiveReading.matches(line, "أنا رايح الشغل، تحب تيجي معايا؟"))
        assertFalse(LiveReading.matches(line, "Where are you going now? Wait five minutes and I will come with you."))
        assertFalse(LiveReading.matches("تمام.", "تمام، أقدر أساعدك في إيه النهارده؟"))
        assertFalse(LiveReading.matches(line, "أكيد! الجملة هي: $line تحب أقراها تاني؟"))
    }

    @Test fun aLostNoAndAnEmptyTranscriptAreRefused() {
        assertFalse(LiveReading.matches("لا، أنا هروح معاك بكرة الصبح", "أنا هروح معاك بكرة الصبح"))
        assertFalse(LiveReading.matches(line, ""))
        assertFalse(LiveReading.matches("...", "..."))
    }

    @Test fun aShortLineIsJudgedMoreLoosely() {
        assertTrue(LiveReading.matches("يلا بينا", "يالا بينا"))
        assertFalse(LiveReading.matches("يلا بينا", "أهلا بيك"))
    }

    @Test fun similarityIsOneForTheSameTextAndZeroForNothing() {
        assertEquals(1.0, LiveReading.similarity("abc", "abc"), 0.0)
        assertEquals(0.0, LiveReading.similarity("abc", ""), 0.0)
        assertEquals(0.75, LiveReading.similarity("abcd", "abcx"), 1e-9)
    }

    @Test fun theOlderLiveModelGetsItsInstructionInTheLineNotInTheSetup() {
        // A real key, Dec 2026: gemini-3.8-live speaks but sends an EMPTY transcript when the instruction is a system instruction.
        assertTrue(LiveReading.instructionInTurn("gemini-3.8-live"))
        assertFalse(LiveReading.instructionInTurn("gemini-4-live"))
        val older = LiveReading.turnText("يلا بينا", "gemini-3.8-live", "calm")
        assertTrue(older.startsWith(LiveReading.instruction("calm")))
        assertTrue(older.endsWith("⟦يلا بينا⟧"))
        assertEquals("⟦يلا بينا⟧", LiveReading.turnText("يلا بينا", "gemini-4-live", "calm"))
        assertEquals("⟦يلا بينا⟧", LiveReading.turnText("يلا بينا"))
    }

    @Test fun marksInsideALineCannotCloseItEarly() {
        assertEquals("⟦(a) (b)⟧", LiveReading.turnText("⟦a⟧ ⟦b⟧", "gemini-4-live"))
        assertTrue(LiveReading.turnText("⟦a⟧", "gemini-3.8-live").endsWith("⟦(a)⟧"))
    }
}
