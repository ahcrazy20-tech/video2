package com.ahcrazy.video2.core.dubbing

/** Free-tier speech requests one (project, model) lane gives per day (measured, see project notes). */
internal const val GEMINI_REQUESTS_PER_LANE_PER_DAY = 10

/** What one speaker still needs from Gemini: how much they say (importance) and how many requests that costs. */
internal data class SpeakerDemand(val speaker: Int, val weight: Int, val requestsIfAlone: Int, val locked: Boolean = false)

/**
 * Smart quota planner. Importance = how much a speaker says. A speaker is never split between two engines (one speaker is
 * one voice), so the plan works per speaker: the most important speakers keep Gemini while the daily quota lasts, the rest
 * go to the backup voices (Azure/Edge) from their first line. [locked] speakers already have Gemini lines and stay on Gemini.
 * [requestsFor] gives the real request count for a set of speakers (batching makes it less than the line count).
 * Returns the speakers to hand to the backup voices; empty when everything fits.
 */
internal fun planBackupSpeakers(demands: List<SpeakerDemand>, capacityRequests: Int, requestsFor: (Set<Int>) -> Int): Set<Int> {
    if (demands.isEmpty() || capacityRequests <= 0) return emptySet()
    val keep = demands.filter { it.locked }.map { it.speaker }.toMutableSet()
    val rest = demands.filter { !it.locked }.sortedByDescending { it.weight }
    val moved = mutableSetOf<Int>()
    for ((i, d) in rest.withIndex()) {
        // The most important speaker always gets Gemini, even when alone they overshoot: waiting is up to the quota mode.
        if (keep.isEmpty() || requestsFor(keep + d.speaker) <= capacityRequests) keep += d.speaker
        else moved += d.speaker
    }
    return moved
}
