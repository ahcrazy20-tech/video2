package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.TranscriptCleaner
import org.junit.Assert.*
import org.junit.Test

class TranscriptCleanerTest {
    private fun cue(i: Int, s: Double, e: Double, text: String) = SubCue(i, s, e, text)
    /** [n] cues of [text], each [len] seconds long, [gap] seconds apart, starting at [from]. */
    private fun run(text: String, n: Int, from: Double = 0.0, len: Double = 2.0, gap: Double = 0.5) =
        (0 until n).map { cue(it, from + it * (len + gap), from + it * (len + gap) + len, text) }

    @Test fun aLongLineSaidThreeTimesInARowIsALoop() {
        val (out, report) = TranscriptCleaner.clean(run("Thank you very much for watching.", 5))
        assertEquals(1, out.size); assertEquals(4, report.loops)
        assertEquals("Thank you very much for watching.", out[0].original)
    }

    @Test fun twoRepeatsOfALongLineAreKept() {
        val (out, report) = TranscriptCleaner.clean(run("I told you not to come here.", 2))
        assertEquals(2, out.size); assertFalse(report.changed)
    }

    @Test fun aShortLineNeedsAMuchLongerRun() {
        assertEquals(5, TranscriptCleaner.clean(run("No.", 5)).first.size)
        assertEquals(1, TranscriptCleaner.clean(run("No.", 6)).first.size)
    }

    @Test fun aPauseBreaksARun() {
        val cues = run("Where were you last night?", 2) + run("Where were you last night?", 2, from = 60.0).map { it.copy(index = it.index + 2) }
        val (out, report) = TranscriptCleaner.clean(cues)
        assertEquals(4, out.size); assertFalse(report.changed)
    }

    @Test fun spellingMarksDoNotHideARepeat() {
        val texts = listOf("شكراً لكم على المشاهدة", "شكرا لكم على المشاهده!", "شُكراً لكم على المشاهدة.")
        val cues = texts.mapIndexed { i, t -> cue(i, i * 3.0, i * 3.0 + 2.0, t) }
        assertEquals(1, TranscriptCleaner.clean(cues).first.size)
    }

    @Test fun musicMarksAreNeverALoop() {
        val (out, report) = TranscriptCleaner.clean(run("♪", 8))
        assertEquals(8, out.size); assertFalse(report.changed)
    }

    @Test fun creditLinesNobodySpokenAreDropped() {
        val cues = listOf(cue(0, 0.0, 2.0, "Hello there."), cue(1, 3.0, 5.0, "Subtitles by the Amara.org community"),
            cue(2, 6.0, 8.0, "ترجمة نانسي قنقر"), cue(3, 9.0, 11.0, "See you tomorrow."))
        val (out, report) = TranscriptCleaner.clean(cues)
        assertEquals(listOf("Hello there.", "See you tomorrow."), out.map { it.original })
        assertEquals(2, report.credits); assertEquals(listOf(0, 1), out.map { it.index })
    }

    @Test fun aRealSentenceThatMentionsACreditStaysWhenItIsLong() {
        val long = "He explained for a long time how the volunteers at amara.org write subtitles for every video on the site, one by one."
        assertTrue(long.length > 90)
        assertEquals(1, TranscriptCleaner.clean(listOf(cue(0, 0.0, 5.0, long))).first.size)
    }

    @Test fun aPhraseRepeatedInsideOneLineIsShortened() {
        assertEquals("Thank you.", TranscriptCleaner.collapseInner("Thank you. Thank you. Thank you. Thank you. Thank you."))
        assertEquals("I love you", TranscriptCleaner.collapseInner("I love you I love you I love you I love you"))
        assertEquals("no no", TranscriptCleaner.collapseInner("no no no no no no"))
        assertEquals("It was very very good", TranscriptCleaner.collapseInner("It was very very very very good"))
    }

    @Test fun normalSpeechIsNotTouchedInside() {
        assertNull(TranscriptCleaner.collapseInner("I said no no no, not today."))
        assertNull(TranscriptCleaner.collapseInner("one two three four five six"))
        assertNull(TranscriptCleaner.collapseInner("hi"))
        assertNull(TranscriptCleaner.collapseInner("a b a b a b"))
    }

    @Test fun anUnchangedTranscriptIsReturnedAsItWas() {
        val cues = run("A different line each time", 1) + listOf(cue(1, 5.0, 7.0, "Something else entirely"))
        val (out, report) = TranscriptCleaner.clean(cues)
        assertSame(cues, out); assertFalse(report.changed)
    }

    @Test fun reportCountsEverything() {
        val cues = run("Thanks for watching, see you next time.", 4) +
            listOf(cue(4, 20.0, 22.0, "Subtitles by the Amara.org community"), cue(5, 30.0, 32.0, "ok ok ok ok ok ok ok"))
        val (out, report) = TranscriptCleaner.clean(cues)
        assertEquals(3, report.loops); assertEquals(1, report.credits); assertEquals(1, report.inner)
        assertEquals(listOf("Thanks for watching, see you next time.", "ok ok"), out.map { it.original })
    }
}
