package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.tasks.TaskQueue
import com.ahcrazy.video2.core.util.StageTime
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.KeepAlive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class DubBgProgress(val done: Int, val total: Int)
internal class DubAlreadyRunning : IllegalStateException("A dub of this video is already queued or running")

/** One registry and execution slot for interactive, one-tap, night, autopilot and upgrade dubs.
 * A queued or cancelling job owns its checkpoint until completion. Different videos wait their turn;
 * no foreground/background job may render to the same files concurrently.
 */
object DubBackground {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val queue = TaskQueue(1)
    val progress = MutableStateFlow<Map<String, DubBgProgress>>(emptyMap())
    val running = MutableStateFlow<Set<String>>(emptySet())
    internal val providers = MutableStateFlow<Map<String, DubProvider>>(emptyMap())

    internal fun reportProvider(videoId: String, provider: DubProvider) {
        if (isRunning(videoId)) providers.update { it + (videoId to provider) }
    }
    internal val queued = queue.waiting

    fun isRunning(videoId: String): Boolean = jobs.containsKey(videoId)
    fun anyRunning(): Boolean = jobs.isNotEmpty()
    fun busy(): Boolean = anyRunning() || KeepAlive.active.isNotEmpty()

    fun report(videoId: String, done: Int, total: Int) {
        if (isRunning(videoId)) progress.update { it + (videoId to DubBgProgress(done, total)) }
    }

    private fun register(videoId: String, job: Job) {
        jobs[videoId] = job
        running.update { it + videoId }
    }

    @Synchronized private fun remove(videoId: String, job: Job) {
        if (jobs.remove(videoId, job)) {
            progress.update { it - videoId }
            providers.update { it - videoId }
            running.update { it - videoId }
        }
    }

    /** The cancellation callback runs on Main if the body never started (including duplicate starts). */
    fun start(videoId: String, onNotStarted: () -> Unit = {}, block: suspend () -> Unit): Job {
        val entered = AtomicBoolean()
        val job = synchronized(this) {
            jobs[videoId]?.let {
                scope.launch { onNotStarted() }
                return it
            }
            val newJob = scope.launch(start = CoroutineStart.LAZY) {
                queue.run(videoId) {
                    entered.set(true)
                    block()
                }
            }
            register(videoId, newJob)
            val began = System.nanoTime()
            newJob.invokeOnCompletion { cause ->
                remove(videoId, newJob)
                DiagLog.log("time", "dub of ${videoId.take(8)}: ${if (cause == null) "ended" else "stopped"} after " +
                    StageTime.format((System.nanoTime() - began) / 1_000_000) + " including queue")
                if (!entered.get()) scope.launch { onNotStarted() }
            }
            newJob
        }
        job.start()
        return job
    }

    /** WorkManager keeps its own job and cancellation; register it as the same kind of owner. */
    internal suspend fun <T> headless(videoId: String, block: suspend () -> T): T {
        val owner = checkNotNull(currentCoroutineContext()[Job])
        synchronized(this) {
            if (isRunning(videoId)) throw DubAlreadyRunning()
            register(videoId, owner)
            reportProvider(videoId, DubProvider.GEMINI)
        }
        try {
            return queue.run(videoId, background = true, block = block)
        } finally {
            remove(videoId, owner)
        }
    }

    fun cancel(videoId: String) { jobs[videoId]?.cancel() }
}
