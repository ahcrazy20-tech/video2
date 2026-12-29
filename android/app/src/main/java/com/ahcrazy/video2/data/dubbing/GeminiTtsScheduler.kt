package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.core.media.DEFAULT_RATE_WAIT_MS
import com.ahcrazy.video2.core.media.MAX_AUTO_RATE_WAIT_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield

/** One lane = one Gemini key with one speech model. Quotas are per project and per model, so each lane has its own limiter. */
internal data class TtsLane(val key: Int, val model: GeminiDubModel) {
    val label: String get() = "${key + 1}·${model.id}"
}

internal val SPEECH_MODELS = setOf(GeminiDubModel.SPEAK, GeminiDubModel.SPEAK_LITE, GeminiDubModel.SPEAK_31, GeminiDubModel.SPEAK_25)

internal enum class LaneState { ACTIVE, COOLING, RETIRED }

/** Why a lane last failed, in plain data so the screen can say it exactly (RPM vs daily vs no free quota vs model missing). */
internal data class LaneError(val status: Int?, val kind: Kind, val quotaId: String? = null, val quotaValue: Long? = null, val retryMs: Long? = null) {
    enum class Kind { DAILY, ZERO, PROJECT, MINUTE, UNKNOWN_LIMIT, MODEL_MISSING, KEY, BUSY, TIMEOUT, NETWORK, OTHER }
}

internal data class LaneStatus(val lane: TtsLane, val state: LaneState, val done: Int, val untilMs: Long, val busy: Boolean,
                               val error: LaneError? = null, val probeAtMs: Long = 0L)

internal data class TtsProgress(val done: Int, val total: Int, val lanes: List<LaneStatus>, val linesPerMin: Double,
                                val etaSeconds: Int?, val otherModelLines: Int,
                                /** Requests this run needs (batches count once) and batches that could not be cut back into lines. */
                                val requests: Int = 0, val badBatches: Int = 0, val attempts: Int = 0)

internal data class TtsSettings(
    val models: List<GeminiDubModel> = listOf(GeminiDubModel.SPEAK, GeminiDubModel.SPEAK_LITE),
    val maxLanes: Int = DEFAULT_MAX_LANES,
    /** true: any lane takes any line (fastest). false: a speaker's lines stay on one model (steadier voice). */
    val mixModels: Boolean = false,
) {
    companion object { const val DEFAULT_MAX_LANES = 40; const val MAX_LANES = 40 }
}

/**
 * The lanes to run: every key with every selected model, capped at [TtsSettings.maxLanes].
 * Keys from the same Google project ([projectOf] returns the same id) share one quota per model, so only the first
 * of them gets a lane for that model; the others would only fight over the same limit.
 */
internal fun buildTtsLanes(keyCount: Int, settings: TtsSettings, projectOf: (Int) -> String? = { null }): List<TtsLane> {
    val models = settings.models.filter { it in SPEECH_MODELS }.distinct()
    if (keyCount <= 0 || models.isEmpty()) return emptyList()
    val seen = mutableSetOf<String>()
    return (0 until keyCount).flatMap { k -> models.map { TtsLane(k, it) } }
        .filter { lane -> seen.add(projectOf(lane.key)?.let { "p$it:${lane.model.id}" } ?: "k${lane.key}:${lane.model.id}") }
        .take(settings.maxLanes.coerceIn(1, TtsSettings.MAX_LANES))
}

/**
 * One speech request. A normal job is one line. A batch job speaks several lines of one speaker in a single request:
 * [take] is the combined take and [members] are the single-line jobs it stands for (the first one gives [number]).
 */
internal class TtsJob(val number: Int, val take: GeminiTake, val members: List<TtsJob> = emptyList()) {
    val numbers: List<Int> get() = if (members.isEmpty()) listOf(number) else members.map { it.number }
    val isBatch: Boolean get() = members.isNotEmpty()
    var attempts = 0
    val avoid = mutableSetOf<TtsLane>()
}

/** A spoken batch could not be cut back into its lines reliably: its lines are asked for one by one instead. */
internal class BatchSplitFailure(val members: List<TtsJob>) : RuntimeException("batch split rejected")

/** [leftover] never reached a lane (all retired); [failed] had their own error. Both fall back to the normal path. */
internal class TtsOutcome(val done: Set<Int>, val failed: Map<Int, Throwable>, val leftover: List<Int>,
                          /** Batches that were cut back into their lines, and batches that were rejected (asked again smaller). */
                          val batchesCut: Int = 0, val batchesRejected: Int = 0)

/** A request that has not answered after this long is treated as a dropped connection and moved to another lane. */
private const val SYNTH_TIMEOUT_MS = 120_000L
/** A lane stopped for a "daily" limit is tried again after this (then doubling, up to an hour): a rejected request costs no quota. */
private const val PROBE_FIRST_MS = 10 * 60_000L
private const val PROBE_MAX_MS = 60 * 60_000L
private const val MAX_JOB_ATTEMPTS = 6
private const val TRACE_EVERY_MS = 60_000L
private const val RETRY_MARGIN_MS = 250L
private val TRANSIENT_BACKOFF_MS = longArrayOf(2_000L, 6_000L, 15_000L)

/**
 * Spreads speech lines over several (key, model) lanes that pull from one shared queue, so throughput grows with the
 * number of lanes instead of waiting on one model one request at a time.
 * - Each lane spaces its own requests ([paceMs]); other lanes keep working while one waits.
 * - A per-minute 429 only cools that lane. A daily/zero/project 429 retires it (and, for a project cap, its key).
 * - A 503 or dropped connection backs that lane off and hands the line to a different lane.
 * - When no lane is left, the unfinished lines are returned so the normal path (other keys, Groq) can finish them.
 */
internal class TtsScheduler(
    private val lanes: List<TtsLane>,
    private val settings: TtsSettings = TtsSettings(),
    private val paceMs: Long = 4_500L,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /** Persist a retirement (survives a restart). */
    private val park: (TtsLane, Long) -> Unit = { _, _ -> },
    /** True if the lane is parked from an earlier run. */
    private val parked: (TtsLane) -> Boolean = { false },
    /** Google project id of a key (null = unknown). Keys of one project share their quota. */
    private val projectOf: (Int) -> String? = { null },
    private val synthTimeoutMs: Long = SYNTH_TIMEOUT_MS,
    /** Gets a one-line summary every [TRACE_EVERY_MS] while lines are being made (the log), so a run that makes no progress says why. */
    private val trace: ((String) -> Unit)? = null,
) {
    private class LaneRuntime(val lane: TtsLane, var pace: Long) {
        var state = LaneState.ACTIVE
        var until = 0L          // wall clock end of cooling or retirement
        var nextAt = 0L         // monotonic time of the next allowed request
        var done = 0
        var busy = false
        var transientStreak = 0
        var shortLimits = 0
        var badRequests = 0     // consecutive HTTP 400 answers: this model rejects what we send
        var error: LaneError? = null
        var probeAt = 0L        // wall clock: when a retired lane may be tried again (0 = never within this run)
        var probeGap = PROBE_FIRST_MS
        var suspect = false     // parked by an earlier run: verified with one real request instead of trusted
    }

    private fun group(lane: TtsLane) = projectOf(lane.key)?.let { "p$it:${lane.model.id}" } ?: "k${lane.key}:${lane.model.id}"
    private fun sameProject(a: TtsLane, b: TtsLane) = a.key == b.key || projectOf(a.key)?.let { it == projectOf(b.key) } == true
    private val groupNext = mutableMapOf<String, Long>()
    private val lock = Mutex()
    private val runtime = lanes.associateWith { LaneRuntime(it, paceMs) }
    private val pending = ArrayDeque<TtsJob>()
    private var inFlight = 0
    private var total = 0
    private val doneLines = mutableSetOf<Int>()
    private val failed = mutableMapOf<Int, Throwable>()
    private val speakerModel = mutableMapOf<String, GeminiDubModel>()
    private val initialModel = mutableMapOf<String, GeminiDubModel>()
    private var otherModel = 0
    private var batchesOk = 0
    private var batchesBad = 0
    private var jobCount = 0
    private var attempts = 0
    private var startedAt = 0L

    private fun live(r: LaneRuntime) = r.state != LaneState.RETIRED
    private fun liveModels() = runtime.values.filter(::live).map { it.lane.model }.toSet()

    private fun retire(lane: TtsLane, untilMs: Long, persist: Boolean = true, probe: Boolean = false, error: LaneError? = null,
                       /** For a limit Google named as daily/zero/project: no probe before this wall-clock time (the quota reset). */
                       probeNotBeforeMs: Long = 0L) {
        val r = runtime.getValue(lane)
        r.state = LaneState.RETIRED
        r.until = untilMs
        r.suspect = false
        if (error != null) r.error = error
        if (probe) {
            r.probeAt = maxOf(wallClock() + r.probeGap, probeNotBeforeMs)
            r.probeGap = (r.probeGap * 2).coerceAtMost(PROBE_MAX_MS)
        } else r.probeAt = 0L
        if (persist) park(lane, untilMs)
    }

    private fun assignSpeakers(jobs: List<TtsJob>) {
        speakerModel.clear()
        val models = liveModels().toList().sortedBy { it.ordinal }
        if (models.isEmpty()) return
        val laneCount = models.associateWith { m -> runtime.values.count { live(it) && it.lane.model == m }.coerceAtLeast(1) }
        val load = models.associateWith { 0.0 }.toMutableMap()
        jobs.groupBy { it.take.voice }.entries.sortedByDescending { e -> e.value.sumOf { it.numbers.size } }.forEach { (voice, lines) ->
            val pick = models.minByOrNull { load.getValue(it) / laneCount.getValue(it) } ?: models.first()
            speakerModel[voice] = pick
            load[pick] = load.getValue(pick) + lines.sumOf { it.numbers.size }
        }
        initialModel.clear(); initialModel.putAll(speakerModel)
    }

    /** The model a speaker's lines are generated with. If that model has no live lane any more, the speaker moves. */
    private fun modelFor(voice: String): GeminiDubModel? {
        val models = liveModels()
        if (models.isEmpty()) return null
        val current = speakerModel[voice]
        if (current != null && current in models) return current
        val counts = pending.groupBy { it.take.voice }.mapValues { e -> e.value.sumOf { it.numbers.size } }
        val loads = models.associateWith { m -> speakerModel.entries.filter { it.value == m }.sumOf { counts[it.key] ?: 0 } }
        return models.minByOrNull { loads.getValue(it) }!!.also { speakerModel[voice] = it }
    }

    private fun eligible(job: TtsJob, r: LaneRuntime): Boolean {
        // An alternative must actually be able to take this speaker. Otherwise all lanes can wait forever.
        val pinned = if (settings.mixModels) null else modelFor(job.take.voice) ?: return false
        if (pinned != null && r.lane.model != pinned) return false
        return r.lane !in job.avoid || runtime.values.none {
            live(it) && (pinned == null || it.lane.model == pinned) && it.lane !in job.avoid
        }
    }

    private fun claim(r: LaneRuntime): TtsJob? {
        val job = pending.firstOrNull { eligible(it, r) } ?: return null
        pending.remove(job)
        inFlight++
        attempts++
        r.busy = true
        if (!settings.mixModels && initialModel[job.take.voice] != r.lane.model) otherModel++
        return job
    }

    private fun snapshot(): TtsProgress {
        val elapsedMin = (clock() - startedAt).coerceAtLeast(1L) / 60_000.0
        val rate = if (doneLines.isEmpty()) 0.0 else doneLines.size / elapsedMin
        val remaining = total - doneLines.size - failed.size
        val eta = if (rate > 0.0 && remaining > 0) (remaining / rate * 60).toInt() else null
        return TtsProgress(doneLines.size, total, runtime.values.map {
            LaneStatus(it.lane, it.state, it.done, it.until, it.busy, it.error, it.probeAt)
        }, rate, eta, otherModel, jobCount, batchesBad, attempts)
    }

    /** "N of M lines done, K failed, J requests in flight; lanes: A active, C cooling, R retired (reasons)". */
    private fun summary(): String {
        val states = runtime.values.groupBy { it.state }
        val why = runtime.values.filter { it.state != LaneState.ACTIVE }.mapNotNull { it.error?.kind?.name }.groupingBy { it }.eachCount()
            .entries.joinToString(", ") { "${it.key} ${it.value}" }
        return "tts: ${doneLines.size} of $total lines done, ${failed.size} failed, $inFlight requests in flight, ${pending.size} waiting; lanes: " +
            "${states[LaneState.ACTIVE]?.size ?: 0} active, ${states[LaneState.COOLING]?.size ?: 0} cooling, ${states[LaneState.RETIRED]?.size ?: 0} retired" +
            if (why.isNotEmpty()) " ($why)" else ""
    }

    private fun finished() = inFlight == 0 && (pending.isEmpty() || runtime.values.none(::live))

    /**
     * Runs [jobs] on the lanes. [synth] makes one request on one lane; [onDone] stores the finished audio (called
     * from a lane's coroutine, one at a time per line). Never throws for a failed line: see [TtsOutcome].
     */
    suspend fun run(jobs: List<TtsJob>, synth: suspend (TtsJob, TtsLane) -> ByteArray,
                    onDone: suspend (TtsJob, ByteArray) -> Unit, onProgress: suspend (TtsProgress) -> Unit = {}): TtsOutcome {
        if (jobs.isEmpty() || lanes.isEmpty()) return TtsOutcome(emptySet(), emptyMap(), jobs.map { it.number })
        lock.withLock {
            // Prefetch reuses the scheduler for missing lines. Keep rate limits but reset round results.
            doneLines.clear()
            failed.clear()
            otherModel = 0
            runtime.values.forEach { it.done = 0 }
            pending.clear(); pending.addAll(jobs.sortedBy { it.number })
            total = jobs.sumOf { it.numbers.size }
            attempts = 0
            jobCount = jobs.size
            batchesOk = 0; batchesBad = 0
            startedAt = clock()
            // A stop saved by an earlier run is a hint, not a fact (it may have been a misread limit): each such lane
            // proves itself with one real request. A real daily limit answers 429 again and costs no quota.
            runtime.values.forEach { if (parked(it.lane)) it.suspect = true }
            assignSpeakers(jobs)
        }
        onProgress(lock.withLock { snapshot() })
        coroutineScope {
            val watcher = trace?.let { say -> launch {
                while (true) {
                    delay(TRACE_EVERY_MS)
                    say(lock.withLock { summary() })
                }
            } }
            lanes.map { lane -> launch { worker(runtime.getValue(lane), synth, onDone, onProgress) } }.forEach { it.join() }
            watcher?.cancel()
        }
        return lock.withLock {
            TtsOutcome(doneLines.toSet(), failed.toMap(), pending.flatMap { it.numbers }, batchesOk, batchesBad)
        }
    }

    private suspend fun worker(r: LaneRuntime, synth: suspend (TtsJob, TtsLane) -> ByteArray,
                               onDone: suspend (TtsJob, ByteArray) -> Unit, onProgress: suspend (TtsProgress) -> Unit) {
        while (true) {
            currentCoroutineContext().ensureActive()
            val gate = lock.withLock {
                if (finished()) return
                if (!live(r)) {
                    // A retired lane comes back for one probe while other lanes are still working.
                    if (r.probeAt <= 0L) return
                    val left = r.probeAt - wallClock()
                    if (left > 0) return@withLock -left.coerceAtMost(5_000L) - 1
                    r.state = LaneState.ACTIVE; r.until = 0L; r.suspect = true
                }
                val wait = maxOf(maxOf(r.nextAt, groupNext[group(r.lane)] ?: 0L) - clock(), if (r.state == LaneState.COOLING) r.until - wallClock() else 0L)
                if (wait <= 0 && r.state == LaneState.COOLING) r.state = LaneState.ACTIVE
                wait
            }
            if (gate < 0) { pause(-gate - 1); continue }
            if (gate > 0) { pause(gate); continue }
            val job = lock.withLock { if (finished()) return; if (maxOf(r.nextAt, groupNext[group(r.lane)] ?: 0L) > clock()) null else claim(r)?.also { r.nextAt = clock() + r.pace; groupNext[group(r.lane)] = r.nextAt } }
            if (job == null) { yield(); pause(150); continue }
            onProgress(lock.withLock { snapshot() })
            var result: ByteArray? = null
            var error: Throwable? = null
            try {
                result = withTimeoutOrNull(synthTimeoutMs) { synth(job, r.lane) }
                if (result == null) error = DubFailure(DubIssue.GEMINI_NETWORK, job.number)
            }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) { error = e }
            if (result != null) {
                try { onDone(job, result) }
                catch (e: CancellationException) { throw e }
                catch (e: Throwable) { error = e; result = null }
            }
            lock.withLock {
                inFlight--
                r.busy = false
                if (result != null) {
                    doneLines += job.numbers; if (job.isBatch) batchesOk++; r.done += job.numbers.size; r.transientStreak = 0; r.shortLimits = 0; r.badRequests = 0; r.suspect = false; r.error = null; r.probeGap = PROBE_FIRST_MS
                } else handleFailure(job, r, error!!)
            }
            onProgress(lock.withLock { snapshot() })
        }
    }

    private fun requeue(job: TtsJob) { pending.addFirst(job) }

    /** A single line that failed for its own reason goes to the normal path; a batch is first taken apart into its lines. */
    private fun failJob(job: TtsJob, error: Throwable) {
        if (job.isBatch) job.members.reversed().forEach(::requeue) else failed[job.number] = error
    }

    private fun handleFailure(job: TtsJob, r: LaneRuntime, error: Throwable) {
        if (error is BatchSplitFailure) {
            // The spoken batch could not be cut reliably: ask for it again as two smaller batches (a pair is asked line by line).
            // After two such failures with no success, every waiting batch is taken apart too (the model is not leaving usable pauses).
            batchesBad++
            halveBatch(error.members).reversed().forEach(::requeue)
            if (batchesBad >= 2 && batchesOk == 0) {
                val waiting = pending.filter { it.isBatch }
                pending.removeAll(waiting.toSet())
                waiting.flatMap { it.members }.sortedBy { it.number }.reversed().forEach(::requeue)
            }
            return
        }
        val e = error as? GeminiHttpFailure
        if (e == null) {
            // A dropped connection is retried on another lane; any other failure is the line's own problem.
            if ((error as? DubFailure)?.issue == DubIssue.GEMINI_NETWORK && ++job.attempts < MAX_JOB_ATTEMPTS) {
                r.error = LaneError(null, LaneError.Kind.NETWORK)
                cool(r, TRANSIENT_BACKOFF_MS[0]); job.avoid += r.lane; requeue(job)
            } else failJob(job, error)
            return
        }
        val now = wallClock()
        when {
            e.isTransient() -> {
                r.error = LaneError(e.status, LaneError.Kind.BUSY, retryMs = e.retryAfterMs)
                r.transientStreak++
                cool(r, if (r.transientStreak >= 4) DEFAULT_RATE_WAIT_MS else
                    maxOf(TRANSIENT_BACKOFF_MS[(r.transientStreak - 1).coerceIn(0, 2)], (e.retryAfterMs ?: 0L).coerceAtMost(30_000L)))
                job.avoid += r.lane
                if (++job.attempts >= MAX_JOB_ATTEMPTS) failJob(job, error) else requeue(job)
            }
            e.issue == DubIssue.GEMINI_LIMIT && e.status == 429 -> {
                val quota = e.quota
                val laneError = LaneError(429, when (quota?.kind) {
                    GeminiQuotaKind.DAILY -> LaneError.Kind.DAILY
                    GeminiQuotaKind.ZERO -> LaneError.Kind.ZERO
                    GeminiQuotaKind.PROJECT -> LaneError.Kind.PROJECT
                    GeminiQuotaKind.SHORT -> LaneError.Kind.MINUTE
                    else -> LaneError.Kind.UNKNOWN_LIMIT
                }, quota?.quotaId, quota?.quotaValue, quota?.waitMs)
                r.error = laneError
                when (quota?.kind) {
                    GeminiQuotaKind.DAILY, GeminiQuotaKind.ZERO, GeminiQuotaKind.PROJECT -> {
                        val reset = nextGeminiDailyReset(now)
                        // A daily quota belongs to the project and model; a billing/project cap to the whole project.
                        val affected = runtime.keys.filter { other ->
                            if (quota?.projectWide == true || quota?.kind == GeminiQuotaKind.PROJECT) sameProject(other, r.lane)
                            else other == r.lane || (other.model == r.lane.model && sameProject(other, r.lane))
                        }
                        // Google named this limit as a daily one: a probe before the reset would only spend a request on a refusal.
                        affected.forEach { retire(it, reset, probe = true, error = laneError, probeNotBeforeMs = reset) }
                    }
                    else -> {
                        r.shortLimits++
                        val advertised = quota?.waitMs ?: DEFAULT_RATE_WAIT_MS
                        // Learn a safer pace only from an explicit requests-per-minute limit.
                        quota?.rpm?.let { rpm -> r.pace = maxOf(r.pace, (60_000L + rpm - 1) / rpm + RETRY_MARGIN_MS) }
                        if (advertised > MAX_AUTO_RATE_WAIT_MS || r.shortLimits > 4) retire(r.lane, now + GeminiRest.UNKNOWN_LIMIT_MS, persist = false, probe = true, error = laneError)
                        else cool(r, advertised.coerceAtLeast(1_000) + RETRY_MARGIN_MS)
                    }
                }
                requeue(job)
            }
            e.issue == DubIssue.GEMINI_KEY_REJECTED || e.issue == DubIssue.GEMINI_AUTH -> {
                val keyError = LaneError(e.status, LaneError.Kind.KEY)
                runtime.keys.filter { it.key == r.lane.key }.forEach { retire(it, now + GeminiRest.BAD_KEY_MS, probe = true, error = keyError) } // only this key, not its project
                requeue(job)
            }
            e.issue == DubIssue.GEMINI_MODEL && e.status == 404 -> {
                val missing = LaneError(404, LaneError.Kind.MODEL_MISSING)
                runtime.keys.filter { it.model == r.lane.model }.forEach { retire(it, now + GeminiRest.BAD_KEY_MS, persist = false, error = missing) }
                requeue(job)
            }
            e.status == 400 -> {
                // A model that rejects our request shape must not take lines down with it: the line goes to another lane,
                // and the lane that keeps refusing is parked for this run (not saved: a later app version may fix the shape).
                val rejected = LaneError(400, LaneError.Kind.OTHER)
                r.error = rejected
                job.avoid += r.lane
                if (++r.badRequests >= 2 && r.done == 0) runtime.keys.filter { it.model == r.lane.model }.forEach { retire(it, now + GeminiRest.BAD_KEY_MS, persist = false, error = rejected) }
                if (++job.attempts >= MAX_JOB_ATTEMPTS) failJob(job, error) else requeue(job)
            }
            else -> { r.error = LaneError(e.status, LaneError.Kind.OTHER); failJob(job, error) }
        }
    }

    private fun cool(r: LaneRuntime, ms: Long) {
        r.state = LaneState.COOLING
        r.until = wallClock() + ms
    }
}
