package com.ahcrazy.video2.core.util

/**
 * Counts drawn frames per screen and says how many of them were slow, so a report from the phone shows where the app stutters
 * (the diagnostics log gets one `perf:` line per screen). Pure, no Android types; [PerfTrace] feeds it from the window's frame metrics.
 */
class FrameTally {
    private class Bucket {
        var frames = 0
        var over16 = 0
        var over33 = 0
        var late: Int? = null
        var worstMs = 0.0
        var worstPhases: String? = null
    }

    private val buckets = linkedMapOf<String, Bucket>()

    /**
     * One finished frame of [screen] that took [totalMs] from the start of input handling until it was handed to the screen.
     * [phases] says where that time went (layout, drawing, ...); it is asked for only when this frame is the slowest so far and slow,
     * so the common frame pays nothing, and the report then names the phase that cost the worst frame.
     * [late] says whether the frame missed the moment the display wanted it (null when the phone cannot tell). It is the honest count
     * of stutter: on a still screen the display itself slows down, and frames of 17 ms are then on time.
     */
    @Synchronized fun add(screen: String, totalMs: Double, late: Boolean? = null, phases: (() -> String)? = null) {
        val b = buckets.getOrPut(screen) { Bucket() }
        b.frames++
        if (totalMs > SLOW_MS) b.over16++
        if (totalMs > STUTTER_MS) b.over33++
        if (late != null) b.late = (b.late ?: 0) + (if (late) 1 else 0)
        if (totalMs > b.worstMs) {
            b.worstMs = totalMs
            b.worstPhases = if (totalMs > SLOW_MS) phases?.invoke() else null
        }
    }

    /**
     * The lines to log, one per screen that drew at least [minFrames] frames since the last call; those screens start counting again.
     * A screen with fewer frames keeps its numbers for the next report (a few frames say nothing).
     */
    @Synchronized fun report(minFrames: Int = MIN_FRAMES): List<String> {
        val lines = mutableListOf<String>()
        val done = mutableListOf<String>()
        for ((screen, b) in buckets) {
            if (b.frames < minFrames) continue
            val percent = b.over16 * 1000 / b.frames / 10.0
            lines += "$screen: ${b.frames} frames, " + (b.late?.let { "$it late, " } ?: "") +
                "${b.over16} over 16 ms ($percent%), ${b.over33} over 33 ms, worst ${b.worstMs.toInt()} ms" + (b.worstPhases?.let { " ($it)" } ?: "")
            done += screen
        }
        done.forEach(buckets::remove)
        return lines
    }

    /** The same lines for every screen that has any frame, whatever the count (used when the app goes to the background). */
    @Synchronized fun flush(): List<String> = report(minFrames = 1)

    companion object {
        const val SLOW_MS = 16.7
        const val STUTTER_MS = 33.4
        const val MIN_FRAMES = 120
    }
}
