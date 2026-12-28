package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.util.StageTime
import com.ahcrazy.video2.data.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.atomic.AtomicLong

/**
 * Asks the batches of a dub text step a few at a time and measures it. [round] runs up to [limit] batches at once; the sum of
 * the time each one took against the time the round took is written by [log] as a `time:` line, so the log says how much faster
 * the step was than one batch after another (the point of asking side by side).
 */
internal class BatchClock(private val label: String, val limit: Int) {
    private val requestMs = AtomicLong()
    private var wallMs = 0L
    private var batches = 0

    suspend fun <T> round(items: List<T>, work: suspend (T) -> Unit) {
        if (items.isEmpty()) return
        val started = System.nanoTime()
        try {
            coroutineScope {
                items.map { item ->
                    async {
                        val own = System.nanoTime()
                        try { work(item) } finally { requestMs.addAndGet((System.nanoTime() - own) / 1_000_000L) }
                    }
                }.awaitAll()
            }
        } finally {
            wallMs += (System.nanoTime() - started) / 1_000_000L
            batches += items.size
        }
    }

    fun log() { if (batches > 0) DiagLog.log("time", StageTime.batches(label, batches, requestMs.get(), wallMs, limit)) }
}

/** Runs [block] and writes how long it took to the log (also when it fails or is stopped), as `time: <tag> took ...`. */
internal suspend fun <T> timedStep(tag: String, block: suspend () -> T): T {
    val started = System.nanoTime()
    var outcome = ""
    try { return block() }
    catch (e: CancellationException) { outcome = " (stopped)"; throw e }
    catch (e: Exception) { outcome = " (failed)"; throw e }
    finally { DiagLog.log("time", "$tag took ${StageTime.format((System.nanoTime() - started) / 1_000_000L)}$outcome") }
}
