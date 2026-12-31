package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.util.GlossaryEntry
import com.ahcrazy.video2.data.offline.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SceneContextTest {
    @Test fun sentenceFragmentsStayTogetherAndSpeakerChangesSplitWithoutLosingCues() {
        val cues = listOf(
            SubCue(0, 0.0, 0.7, "When we got", speaker = "1"),
            SubCue(1, 0.7, 1.5, "to the river,", speaker = "1"),
            SubCue(2, 1.5, 2.2, "we stopped.", speaker = "1"),
            SubCue(3, 2.3, 3.1, "Why?", speaker = "2"),
            SubCue(4, 12.0, 13.0, "New topic.", speaker = "2")
        )
        val groups = SceneContext.groups(cues, 0, cues.size)
        assertEquals(listOf(SceneContext.Group(0, 3), SceneContext.Group(3, 1), SceneContext.Group(4, 1)), groups)
        assertEquals(cues, groups.flatMap { cues.subList(it.start, it.start + it.count) })
        assertEquals(listOf("Why?"), SceneContext.background(cues, groups.first()).after)
        assertEquals(cues.take(3).map { it.original }, SceneContext.background(cues, groups[1]).before)
        assertTrue(SceneContext.background(cues, groups.last()).before.isEmpty())
    }

    @Test fun contextCrossesBatchBoundaryButNeverLongPause() {
        val cues = listOf(
            SubCue(0, 0.0, 1.0, "Old scene"),
            SubCue(1, 8.0, 9.0, "The river was rising."),
            SubCue(2, 9.0, 10.0, "She stood by the bank."),
            SubCue(3, 10.0, 11.0, "Then moved uphill."),
            SubCue(4, 20.0, 21.0, "Different scene")
        )
        val context = SceneContext.background(cues, SceneContext.Group(2, 1))
        assertEquals(listOf(cues[1].original), context.before)
        assertEquals(listOf(cues[3].original), context.after)
        val output = translateLines(listOf(cues[2].original), "Arabic", 7, context) { prompt, _ ->
            assertTrue(prompt.contains("The river was rising."))
            assertTrue(prompt.contains("Then moved uphill."))
            assertFalse(prompt.contains("Old scene"))
            assertEquals(cues[2].original, prompt.substringAfter("[Source Text]\n"))
            "وقفت عند ضفة النهر."
        }
        assertEquals(1, output.size)
        assertEquals(cues[2], cues[2].copy(translated = output.single()).copy(translated = cues[2].translated))
    }

    @Test fun contextBudgetDoesNotCutTermsAndOldCheckpointsKeepTheirNames() {
        val cues = (0..30).map { i -> SubCue(i, i.toDouble(), i + 1.0, "line $i " + "x".repeat(77)) }
        val context = SceneContext.background(cues, SceneContext.Group(15, 1))
        assertTrue(context.before.size <= 8 && context.after.size <= 8)
        assertTrue(context.before.sumOf { it.length } <= 560)
        assertTrue(context.after.sumOf { it.length } <= 560)
        assertTrue((context.before + context.after).all { value -> cues.any { it.original == value } })
        val dir = File("fixture")
        assertEquals("offline-mt-hymt2-1p8b-q4-ar", OfflinePipeline.translationCheckpoint(dir, SubLang.AR, OfflineModel.HYMT_LITE).name)
        assertTrue(OfflinePipeline.translationCheckpoint(dir, SubLang.AR, OfflineModel.HYMT3_LITE).name.contains(SceneContext.VERSION))
        assertEquals("cues-translated-hymt2-1p8b-q4-ar.json",
            OfflinePipeline.translatedCuesFile(dir, "ar", OfflineModel.HYMT_LITE).name)
        assertTrue(OfflinePipeline.translatedCuesFile(dir, "ar", OfflineModel.HYMT3_LITE).name.contains(SceneContext.VERSION))
    }

    @Test fun experimentalStreamingWaitsForSameLookaheadAsFinalTranslation() {
        val cues = (0..13).map { i -> SubCue(i, i.toDouble(), i + 1.0, "source fragment $i") }
        // First partition is six cues; experimental context needs another eight, old context only two.
        assertNotNull(translationBatch(cues.take(8), 0, false, OfflineModel.HYMT_LITE))
        assertNull(translationBatch(cues.take(8), 0, false, OfflineModel.HYMT3_LITE))
        assertEquals(translationBatch(cues, 0, true, OfflineModel.HYMT3_LITE),
            translationBatch(cues, 0, false, OfflineModel.HYMT3_LITE))
        val batch = translationBatch(cues, 0, false, OfflineModel.HYMT3_LITE)!!
        assertEquals(SceneContext.background(cues, SceneContext.Group(0, batch.size)).background(),
            SceneContext.background(cues + SubCue(14, 14.0, 15.0, "later dialogue"),
                SceneContext.Group(0, batch.size)).background())
    }

    @Test fun actualScenePromptKeepsCompleteCuesBeyondOldTwoHundredCharacterLimit() {
        val cue = "x".repeat(110) + " finalword"
        val context = SubtitleContext(before = listOf(cue, cue, cue, cue), completeSceneCues = true)
        val sent = context.background().substringAfter("Previous lines: ")
        assertEquals(listOf(cue, cue, cue).joinToString(" "), sent)
        assertTrue(sent.length > 200)
        assertFalse(sent.contains("…"))
    }

    @Test fun glossaryAndKnownSameSpeakerMemoryAreReadOnlyAndSceneBounded() {
        val previous = SubCue(0, 0.0, 1.0, "The river bank", "ضفة النهر", speaker = "speaker A")
        val current = SubCue(1, 1.1, 2.0, "The river bank", speaker = "speaker A")
        val terms = listOf(GlossaryEntry("river bank", "ضفة النهر"), GlossaryEntry("unrelated", "مختلف"))
        val context = SceneContext.background(listOf(previous, current), SceneContext.Group(1, 1), listOf(previous), terms)
        assertTrue(context.background().contains("Term: river bank = ضفة النهر"))
        assertTrue(context.background().contains("Known speaker label: speaker A"))
        assertTrue(context.background().contains("Earlier same-speaker wording: The river bank = ضفة النهر"))
        assertFalse(context.background().contains("unrelated"))
        assertEquals("", current.translated)
        val unknown = current.copy(speaker = "")
        assertFalse(SceneContext.background(listOf(previous, unknown), SceneContext.Group(1, 1),
            listOf(previous), terms).background().contains("same-speaker"))
        val separated = current.copy(startSec = 10.0, endSec = 11.0)
        assertFalse(SceneContext.background(listOf(previous, separated), SceneContext.Group(1, 1),
            listOf(previous), terms).background().contains("same-speaker"))
        val other = current.copy(speaker = "speaker B")
        assertFalse(SceneContext.background(listOf(previous, other), SceneContext.Group(1, 1),
            listOf(previous), terms).background().contains("same-speaker"))
    }

    @Test fun egyptianStyleIsOptInAndSurvivesContextRetry() {
        val context = SubtitleContext(before = listOf("Earlier dialogue"), completeSceneCues = true, egyptian = true)
        var attempts = 0
        val result = translateLines(listOf("What now?"), "Arabic", 1, context) { prompt, _ ->
            attempts++
            assertTrue(prompt.contains("spoken Egyptian Arabic"))
            if (attempts == 1) null else "إيه دلوقتي؟"
        }
        assertEquals(2, attempts)
        assertEquals(listOf("إيه دلوقتي؟"), result)
        translateLines(listOf("What now?"), "Arabic", 1) { prompt, _ ->
            assertFalse(prompt.contains("Egyptian"))
            "ماذا الآن؟"
        }
    }

    @Test fun explicitUnknownIsNotACharacterAndKnownChangeStillCreatesBoundary() {
        val a = SubCue(0, 0.0, 1.0, "We should go", speaker = "A")
        val unknown = SubCue(1, 1.0, 2.0, "We should go", speaker = "unknown")
        val b = SubCue(2, 2.0, 3.0, "We should go", speaker = "B")
        val cues = listOf(a, unknown, b)
        assertEquals(listOf(SceneContext.Group(0, 2), SceneContext.Group(2, 1)), SceneContext.groups(cues, 0, 3))
        assertFalse(SceneContext.background(cues, SceneContext.Group(0, 2)).background().contains("Known speaker label"))
        assertFalse(SceneContext.background(cues, SceneContext.Group(1, 1)).background().contains("Known speaker label"))
        assertTrue(SceneContext.background(cues, SceneContext.Group(2, 1)).background().contains("Known speaker label: B"))
        assertEquals("unknown", cues[1].speaker)
    }
}
