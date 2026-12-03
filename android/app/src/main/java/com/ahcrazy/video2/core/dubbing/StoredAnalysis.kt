package com.ahcrazy.video2.core.dubbing

/**
 * One line of dubbing notes saved next to the subtitles (times in seconds on the video timeline). [fromText] means the notes
 * were guessed from the dialogue text alone, so nobody listened to the audio for them.
 */
internal data class StoredCue(val start: Double, val end: Double, val speaker: String, val register: GeminiRegister,
                              val tone: GeminiTone, val reaction: GeminiReaction?, val fromText: Boolean = false)

/**
 * Builds the dubbing direction (who speaks each line, which voice, what tone) from notes saved with the subtitles, so the
 * original audio does not have to be uploaded again. Returns null when the notes do not cover at least 9 of 10 lines
 * (the caller then listens to the audio as before). A line without notes takes the speaker of the line before it, marked uncertain.
 */
internal fun storedDirection(plan: DubPlan, cues: List<StoredCue>): GeminiDirection? {
    if (plan.lines.isEmpty() || cues.isEmpty()) return null
    val sorted = cues.sortedBy { it.start }
    val hits = plan.lines.map { line ->
        val mid = (line.start + line.end) / 2.0 / DUB_SAMPLE_RATE
        sorted.firstOrNull { mid >= it.start - 0.05 && mid <= it.end + 0.05 }
    }
    if (hits.count { it != null } * 10 < plan.lines.size * 9) return null
    // Speakers are numbered in the order they first appear.
    val ids = hits.filterNotNull().map { it.speaker }.distinct().withIndex().associate { (i, label) -> label to i + 1 }
    if (ids.isEmpty()) return null
    val matches = HashMap<Int, GeminiMatch>()
    val performance = HashMap<Int, GeminiPerformance>()
    val guesses = HashMap<Int, MutableList<GeminiRegister>>()
    var current = 1
    plan.lines.forEachIndexed { i, line ->
        val hit = hits[i]
        if (hit == null) {
            matches[line.number] = GeminiMatch(current, uncertain = true, estimated = true)
        } else {
            current = ids.getValue(hit.speaker)
            matches[line.number] = GeminiMatch(current, uncertain = false, estimated = hit.fromText)
            // A reaction is only believed when someone heard it in the audio.
            performance[line.number] = GeminiPerformance(hit.tone, hit.reaction.takeIf { !hit.fromText })
            if (hit.register != GeminiRegister.UNKNOWN) guesses.getOrPut(current) { mutableListOf() }.add(hit.register)
        }
    }
    return directGeminiCast(GeminiAttribution(matches, ids.values.toList()), guesses, performance)
}
