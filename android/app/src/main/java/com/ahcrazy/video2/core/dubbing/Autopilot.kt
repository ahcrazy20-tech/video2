package com.ahcrazy.video2.core.dubbing

import com.ahcrazy.video2.core.model.SavedVideo

/** One video the autopilot should take through translation and dubbing, in the language of the show's earlier dubbed episodes. */
internal data class AutopilotTask(val video: SavedVideo, val targetLang: String, val needsSubtitles: Boolean)

/**
 * Which videos the autopilot works on: episodes of a show (same [SeriesKey]) that already has at least one finished dub, and
 * that are not dubbed themselves. Pure, so it is unit-tested; the worker does the actual translating and dubbing.
 */
internal object AutopilotPlan {
    fun candidates(videos: List<SavedVideo>, triedRecently: Set<String>, limit: Int = 3): List<AutopilotTask> {
        val groups = videos.groupBy { SeriesKey.of(it.title) }.filterKeys { it != null }
        val out = ArrayList<AutopilotTask>()
        for ((_, episodes) in groups) {
            val dubbed = episodes.filter { it.dubbedInfo != null && !it.dubbedInfo.partial }
            if (dubbed.isEmpty()) continue
            val target = dubbed.maxByOrNull { it.createdAt }?.subtitleTargetLang?.takeIf { it.isNotBlank() } ?: "ar"
            episodes.filter { (it.dubbedInfo == null || it.dubbedInfo.partial) && it.id !in triedRecently }
                .sortedBy { it.createdAt }
                .forEach { out.add(AutopilotTask(it, target, needsSubtitles = it.subtitleFiles["target"].isNullOrBlank())) }
        }
        return out.sortedBy { it.video.createdAt }.take(limit)
    }
}
