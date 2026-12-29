package com.ahcrazy.video2.data.dubbing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Lines done and total of a dub that is running in the background. */
data class DubBgProgress(val done: Int, val total: Int)

/**
 * Dubs run here, in a scope that belongs to the app and not to the dubbing sheet. Closing the sheet, leaving the app or
 * turning the screen off no longer stops a dub (the KeepAlive foreground service keeps the process alive); only the
 * Stop button does. Re-opening the sheet picks the running job up again through [progress] and [isRunning].
 */
object DubBackground {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = ConcurrentHashMap<String, Job>()

    /** Progress of every running dub, by video id. */
    val progress = MutableStateFlow<Map<String, DubBgProgress>>(emptyMap())

    /** Ids of the videos that have a dub job right now, so a screen can show a row before the first line is counted. */
    val running = MutableStateFlow<Set<String>>(emptySet())

    fun isRunning(videoId: String): Boolean = jobs[videoId]?.isActive == true
    fun anyRunning(): Boolean = jobs.values.any { it.isActive }

    /** Night, autopilot and upgrade dubs run from WorkManager, not from [start]; they count here so cleaning tools can wait for them. */
    private val headless = java.util.concurrent.atomic.AtomicInteger(0)
    fun headlessStarted() { headless.incrementAndGet() }
    fun headlessEnded() { headless.updateAndGet { (it - 1).coerceAtLeast(0) } }

    /** Any dub or other long background job working now: files in the cache folder and the saved progress must not be wiped under it. */
    fun busy(): Boolean = anyRunning() || headless.get() > 0 || com.ahcrazy.video2.data.KeepAlive.active.isNotEmpty()

    fun report(videoId: String, done: Int, total: Int) {
        progress.update { it + (videoId to DubBgProgress(done, total)) }
    }

    /** Starts [block] for [videoId]; the entry is removed when it ends, however it ends. */
    @Synchronized fun start(videoId: String, block: suspend () -> Unit): Job {
        jobs[videoId]?.takeUnless { it.isCompleted }?.let { return it }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { block() }
        jobs[videoId] = job
        running.update { it + videoId }
        val began = System.currentTimeMillis()
        job.invokeOnCompletion { cause ->
            // The whole dub, from the tap to the end: the sum of the `time:` lines of its steps plus what they do not cover.
            com.ahcrazy.video2.data.DiagLog.log("time", "dub of ${videoId.take(8)}: ${if (cause == null) "ended" else "stopped"} after " +
                com.ahcrazy.video2.core.util.StageTime.format(System.currentTimeMillis() - began) + " in all")
            synchronized(this) {
                if (jobs.remove(videoId, job)) {
                    progress.update { it - videoId }
                    running.update { it - videoId }
                }
            }
        }
        job.start()
        return job
    }

    fun cancel(videoId: String) { jobs[videoId]?.cancel() }
}
