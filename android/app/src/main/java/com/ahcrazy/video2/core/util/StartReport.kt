package com.ahcrazy.video2.core.util

/**
 * The start line of the diagnostics log. Android may start the process hours before the app is opened (a night job, an alarm); times
 * counted from the process start then say nothing (one report read "first frame +12389404 ms"), so they are counted from the opening.
 */
object StartReport {
    /** The mark set when the activity begins to open. */
    const val OPENING = "activity starting"
    private const val BACKGROUND_GAP_MS = 5_000L

    /** [marks] are (name, ms since the process started) in the order they were set. */
    fun line(build: String, marks: List<Pair<String, Long>>): String {
        fun list(items: List<Pair<String, Long>>, base: Long) = items.joinToString(", ") { (name, at) -> "$name +${at - base} ms" }
        val opening = marks.indexOfFirst { it.first == OPENING }
        val before = marks.getOrNull(opening - 1)?.second
        if (opening > 0 && before != null && marks[opening].second - before > BACKGROUND_GAP_MS) {
            val base = marks[opening].second
            return "opened, the process was already running for ${base / 60_000} min (build $build): " + list(marks.drop(opening + 1), base)
        }
        return "cold start (build $build): " + list(marks, 0L)
    }
}
