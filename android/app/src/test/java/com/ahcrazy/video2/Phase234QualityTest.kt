package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.RefineGuard
import com.ahcrazy.video2.core.util.SceneBatcher
import com.ahcrazy.video2.core.util.SeriesMemory
import com.ahcrazy.video2.core.util.TranscriptConsensus
import com.ahcrazy.video2.core.util.TranscriptGaps
import com.ahcrazy.video2.core.util.TranslationContext
import com.ahcrazy.video2.core.util.TranslationPrompts
import com.ahcrazy.video2.core.util.TranslationReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Phase234QualityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun findWithSpeechSkipsSilentGapAndFindsSpeechGap() {
        val cues = listOf(
            SubCue(0, 0.0, 5.0, "Hello"),
            SubCue(1, 30.0, 35.0, "After silence"),
            SubCue(2, 52.0, 57.0, "After missed speech")
        )
        // 100 frames/sec for 60 s = 6000 frames
        val mask = BooleanArray(6000)
        // Gap 1 (5..30 s): silence (all false)
        // Gap 2 (35..52 s = 17 s): has clear speech in frames 3800..4500
        for (i in 3800 until 4500) mask[i] = true
        val gaps = TranscriptGaps.findWithSpeech(cues, 60.0, mask, frameSec = 0.01, minGap = 12.0)
        assertEquals(1, gaps.size)
        assertEquals(35.0, gaps[0].startSec, 0.01)
        assertEquals(52.0, gaps[0].endSec, 0.01)
    }

    @Test fun consensusJudgeSystemIncludesHintWhenProvided() {
        val plain = TranscriptConsensus.judgeSystem("Arabic")
        val hinted = TranscriptConsensus.judgeSystem("Arabic", "Cairo, Ahmed")
        assertFalse(plain.contains("Cairo"))
        assertTrue(hinted.contains("Cairo, Ahmed"))
    }

    @Test fun sceneBatcherCutsAtNaturalPauseAndSpeakerChange() {
        val cues = (0 until 30).map { i ->
            val extraGap = if (i >= 18) 6.0 else 0.0
            val sp = if (i < 18) "Speaker_1" else "Speaker_2"
            SubCue(i, i * 2.0 + extraGap, i * 2.0 + 1.5 + extraGap, "Line $i.", speaker = sp)
        }
        val ranges = SceneBatcher.batchRanges(cues, targetSize = 20, slackBefore = 5, slackAfter = 4)
        assertEquals(2, ranges.size)
        assertEquals(0..17, ranges[0])
        assertEquals(18..29, ranges[1])
    }

    @Test fun aroundIncludesUpToFiveSpeakerTaggedLines() {
        val cues = (0 until 12).map { i ->
            SubCue(i, i * 2.0, i * 2.0 + 1.5, "Line $i", speaker = "S${i % 2}", voice = if (i % 2 == 0) "male" else "female")
        }
        val ctx = TranslationPrompts.around(cues, 5, 6, TranslationContext())
        assertEquals(5, ctx.before.size)
        assertEquals(5, ctx.after.size)
        assertTrue(ctx.before.first().startsWith("[S0/male]:"))
        assertTrue(ctx.after.first().startsWith("[S1/female]:"))
    }

    @Test fun seriesMemoryPreservesPinnedGlossaryEntriesWhenFull() {
        val memory = SeriesMemory(temp.newFolder("mem"), maxChars = 60)
        memory.remember("Show E01", "Hero = البطل\nThis is a long free-form note from episode one")
        memory.remember("Show E02", "Another very long note that should not evict hero")
        assertTrue(memory.recall("Show E03").contains("Hero = البطل"))
    }

    @Test fun refineGuardRejectsNegationFlipTagsAndDigits() {
        assertTrue(RefineGuard.accept("I went home", "I went home."))
        assertFalse(RefineGuard.accept("I did not go", "I did go"))
        assertFalse(RefineGuard.accept("[laughs] Funny", "Funny"))
        assertFalse(RefineGuard.accept("♪La la la", "La la la"))
        assertFalse(RefineGuard.accept("Call 555 now", "Call 999 now"))
    }

    @Test fun translationReviewAcceptGuardsNegationTagsAndGlossary() {
        val glossary = listOf("Professor" to "البروفيسور")
        assertTrue(TranslationReview.accept("Hello world", "مرحبا عالم", "أهلاً بالعالم"))
        assertFalse(TranslationReview.accept("He did not go", "مش رايح", "رايح", glossary))
        assertFalse(TranslationReview.accept("[laughs] yes", "[laughs] أيوة", "أيوة", glossary))
        assertFalse(TranslationReview.accept("Call Professor now", "كلم البروفيسور دلوقتي", "كلم الأستاذ دلوقتي", glossary))
    }
}
