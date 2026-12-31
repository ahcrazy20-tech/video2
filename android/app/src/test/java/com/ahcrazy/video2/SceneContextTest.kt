package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.SubLang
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
}
