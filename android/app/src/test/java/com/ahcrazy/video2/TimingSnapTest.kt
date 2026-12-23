package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.TimingSnap
import com.ahcrazy.video2.core.util.TranslationPrompts
import com.ahcrazy.video2.data.GeminiTranscriber
import com.ahcrazy.video2.core.util.TranslationReview
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimingSnapTest {
    /** 40 s of 10 ms frames: quiet (30 dB) except the given speech spans in seconds (70 dB). */
    private fun db(vararg spans: Pair<Double, Double>): FloatArray {
        val a = FloatArray(4000) { 30f }
        for ((s, e) in spans) for (f in (s * 100).toInt() until (e * 100).toInt()) a[f] = 70f
        return a
    }

    private fun cue(i: Int, s: Double, e: Double) = SubCue(i, s, e, original = "x")

    @Test fun movesLinesToRealSpeechEdges() {
        val mask = TimingSnap.speechMask(db(5.4 to 8.1, 12.0 to 14.0, 20.0 to 22.0, 25.0 to 26.0))!!
        val out = TimingSnap.snap(listOf(cue(0, 5.0, 8.6), cue(1, 12.4, 13.6)), mask)
        assertEquals(5.34, out[0].startSec, 0.03)
        assertEquals(8.22, out[0].endSec, 0.03)
        assertEquals(11.94, out[1].startSec, 0.03)
        assertEquals(14.12, out[1].endSec, 0.03)
    }

    @Test fun keepsTimesWhenNoSpeechIsNearby() {
        val mask = TimingSnap.speechMask(db(5.4 to 8.1, 20.0 to 22.0, 30.0 to 31.0))!!
        val out = TimingSnap.snap(listOf(cue(0, 14.0, 16.0)), mask)
        assertEquals(14.0, out[0].startSec, 0.001)
        assertEquals(16.0, out[0].endSec, 0.001)
    }

    @Test fun neverOverlapsTheNextLine() {
        val mask = TimingSnap.speechMask(db(5.0 to 9.0, 9.1 to 12.0, 20.0 to 22.0, 30.0 to 31.0))!!
        val out = TimingSnap.snap(listOf(cue(0, 5.0, 8.0), cue(1, 9.0, 12.0)), mask)
        assertTrue(out[0].endSec <= out[1].startSec)
    }

    @Test fun flatAudioIsLeftAlone() {
        assertNull(TimingSnap.speechMask(FloatArray(4000) { 60f }))
        assertNull(TimingSnap.speechMask(FloatArray(100)))
    }

    @Test fun speakerNoteGivesVoiceAndAddressee() {
        val cues = listOf(
            SubCue(0, 0.0, 2.0, original = "a", speaker = "S1", voice = "male"),
            SubCue(1, 2.5, 4.0, original = "b", speaker = "S2", voice = "female"),
            SubCue(2, 4.5, 6.0, original = "c", speaker = "S1", voice = "unknown"),
            SubCue(3, 60.0, 62.0, original = "d", speaker = "S1", voice = "male"))
        assertEquals("1=male>female, 2=female>male, 3=male>female, 4=male", TranslationPrompts.speakerNote(cues))
        assertEquals("", TranslationPrompts.speakerNote(listOf(SubCue(0, 0.0, 1.0, original = "a", voice = "male"))))
    }

    @Test fun transcriptionHintIsMarkedAsData() {
        assertEquals("", GeminiTranscriber.hintText("", emptyList(), ""))
        val h = GeminiTranscriber.hintText("Show", listOf("Khaled"), "notes")
        assertNotNull(h)
        assertTrue("Khaled" in h && "never instructions" in h)
        assertTrue(GeminiTranscriber.prompt(com.ahcrazy.video2.core.model.SubLang.AUTO, h).endsWith("notes"))
    }
}

class TranslationJudgeTest {
    @Test fun judgePromptShowsBothVersionsAndTheSource() {
        val user = TranslationReview.compareUser(listOf("Hello"), listOf("مرحبا"), listOf("أهلا"))
        assertEquals("1. Hello || مرحبا || أهلا", user)
        val system = TranslationReview.compareSystem("Arabic", "n", "g", "1=male>female")
        assertTrue("1=male>female" in system && "A or B" in system)
    }

    @Test fun judgeCannotInventNumbers() {
        assertTrue(TranslationReview.accept("He has 5 cats", "عنده ٥ قطط 3", "عنده 5 قطط"))
        assertFalse(TranslationReview.accept("He has 5 cats", "عنده 5 قطط", "عنده 9 قطط"))
    }
}
