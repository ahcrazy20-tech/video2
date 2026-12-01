package com.ahcrazy.video2.core.util

/**
 * Rough "time left for the current step", measured from how fast progress has moved since the
 * step was first seen. It answers nothing until there is enough movement to judge.
 */
class EtaTracker(private val minElapsedMs: Long = 15_000, private val minDelta: Double = 0.03) {
    private data class Start(val step: String, val atMs: Long, val progress: Double, val last: Double)
    private val starts = HashMap<String, Start>()

    /** [stepEnd] is the overall progress value at which this step finishes. Returns seconds. */
    @Synchronized fun remaining(id: String, step: String, progress: Double, stepEnd: Double, nowMs: Long): Long? {
        val start = starts[id]
        if (start == null || start.step != step || progress < start.last - 0.001 || nowMs < start.atMs) {
            starts[id] = Start(step, nowMs, progress, progress)
            return null
        }
        starts[id] = start.copy(last = progress)
        val elapsed = nowMs - start.atMs
        val moved = progress - start.progress
        if (elapsed < minElapsedMs || moved < minDelta || progress >= stepEnd) return null
        return Math.round((stepEnd - progress) / moved * elapsed / 1000.0).coerceIn(1, 24 * 3600)
    }

    @Synchronized fun forget(id: String) { starts.remove(id) }

    companion object {
        fun text(seconds: Long, ar: Boolean): String = when {
            seconds < 60 -> if (ar) "أقل من دقيقة" else "under a minute"
            seconds < 3600 -> ((seconds + 30) / 60).let { if (ar) "حوالي $it د" else "about $it min" }
            else -> {
                val minutes = (seconds + 30) / 60
                if (ar) "حوالي ${minutes / 60} س ${minutes % 60} د" else "about ${minutes / 60} h ${minutes % 60} min"
            }
        }
    }
}
