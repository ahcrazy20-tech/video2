package com.ahcrazy.video2.core.util

/**
 * Words for the `time:` lines of the diagnostics log: how long a step of a transcription, translation or dub took, and for the
 * steps whose requests run side by side how much of the work overlapped. Pure, so the wording is tested.
 */
object StageTime {
    /** 800 ms → "0.8 s", 37,400 → "37 s", 250,000 → "4 min 10 s", 3,725,000 → "1 h 2 min". */
    fun format(ms: Long): String {
        val m = ms.coerceAtLeast(0L)
        return when {
            m < 10_000 -> String.format(java.util.Locale.ROOT, "%.1f s", m / 1000.0)
            m < 60_000 -> "${(m + 500) / 1000} s"
            m < 3_600_000 -> { val s = (m + 500) / 1000; "${s / 60} min ${s % 60} s" }
            else -> { val min = (m + 30_000) / 60_000; "${min / 60} h ${min % 60} min" }
        }
    }

    /**
     * One step whose [batches] were asked [limit] at a time: the requests added up to [requestMs] while [wallMs] passed on the
     * clock. The ratio is how much faster it was than asking them one after another (1.0x = no overlap).
     */
    fun batches(label: String, batches: Int, requestMs: Long, wallMs: Long, limit: Int): String {
        val ratio = if (wallMs > 0) requestMs.toDouble() / wallMs else 1.0
        return "$label: $batches batches, ${format(requestMs)} of requests in ${format(wallMs)} " +
            "(${String.format(java.util.Locale.ROOT, "%.1f", ratio.coerceAtLeast(1.0))}x, up to $limit at once)"
    }
}
