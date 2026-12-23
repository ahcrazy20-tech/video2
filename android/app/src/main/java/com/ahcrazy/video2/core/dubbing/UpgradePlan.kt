package com.ahcrazy.video2.core.dubbing

/**
 * Progressive dub: a speaker who was given to a backup voice (Edge, Azure, phone voices) on day one can move to Gemini later,
 * when the daily quota is back. A speaker is never split between two voices, so the upgrade works per whole speaker: the most
 * important speakers go first, and a speaker is taken only when the requests of everyone chosen still fit [capacityRequests].
 * [requestsFor] gives the real request count of a set of speakers (batching makes it less than the line count). A speaker that
 * is too big for today is skipped, so a smaller one can still use the quota; it gets its turn on a day with more quota or once
 * part of its lines were made. Returns the speakers to move back to Gemini.
 */
internal fun pickUpgradeSpeakers(demands: List<SpeakerDemand>, capacityRequests: Int, requestsFor: (Set<Int>) -> Int): Set<Int> {
    if (capacityRequests <= 0) return emptySet()
    val chosen = mutableSetOf<Int>()
    for (d in demands.filter { it.requestsIfAlone > 0 }.sortedByDescending { it.weight }) {
        if (requestsFor(chosen + d.speaker) <= capacityRequests) chosen += d.speaker
    }
    return chosen
}

/** True when a finished dub still has speakers on backup voices, so the nightly upgrade has something to do. */
internal fun needsUpgrade(backupSpeakers: Set<Int>, finished: Boolean) = finished && backupSpeakers.isNotEmpty()
