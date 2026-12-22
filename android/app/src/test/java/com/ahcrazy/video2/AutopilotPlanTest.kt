package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.AutopilotPlan
import com.ahcrazy.video2.core.model.DubbedInfo
import com.ahcrazy.video2.core.model.SavedVideo
import org.junit.Assert.*
import org.junit.Test

class AutopilotPlanTest {
    private fun video(id: String, title: String, at: Long, dubbed: Boolean = false, partial: Boolean = false, target: Boolean = false) =
        SavedVideo(id = id, title = title, sourceUrl = "u", localPath = "/p", createdAt = at,
            dubbedInfo = if (dubbed) DubbedInfo("gemini", "v", "ar", at, 10.0, partial = partial) else null,
            subtitleFiles = if (target) mapOf("target" to "/t.srt") else emptyMap(), subtitleTargetLang = if (dubbed) "ar" else null)

    @Test fun newEpisodeOfADubbedShowIsPicked() {
        val list = listOf(video("1", "Great Show Episode 1", 1, dubbed = true), video("2", "Great Show Episode 2", 2), video("3", "Other Thing Episode 1", 3))
        val tasks = AutopilotPlan.candidates(list, emptySet())
        assertEquals(listOf("2"), tasks.map { it.video.id })
        assertTrue(tasks[0].needsSubtitles)
        assertEquals("ar", tasks[0].targetLang)
    }

    @Test fun episodesWithCaptionsSkipTranslation() {
        val list = listOf(video("1", "Great Show Episode 1", 1, dubbed = true), video("2", "Great Show Episode 2", 2, target = true))
        assertFalse(AutopilotPlan.candidates(list, emptySet())[0].needsSubtitles)
    }

    @Test fun recentlyTriedAndNonSeriesAreSkipped() {
        val list = listOf(video("1", "Great Show Episode 1", 1, dubbed = true), video("2", "Great Show Episode 2", 2))
        assertTrue(AutopilotPlan.candidates(list, setOf("2")).isEmpty())
        assertTrue(AutopilotPlan.candidates(listOf(video("9", "Solo Movie", 1)), emptySet()).isEmpty())
    }

    @Test fun partialDubCountsAsUnfinishedAndLimitApplies() {
        val list = listOf(video("1", "Great Show Episode 1", 1, dubbed = true), video("2", "Great Show Episode 2", 2, dubbed = true, partial = true),
            video("3", "Great Show Episode 3", 3), video("4", "Great Show Episode 4", 4), video("5", "Great Show Episode 5", 5))
        assertEquals(listOf("2", "3", "4"), AutopilotPlan.candidates(list, emptySet()).map { it.video.id })
    }
}
