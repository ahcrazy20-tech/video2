package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.media.DEFAULT_RATE_WAIT_MS
import com.ahcrazy.video2.core.media.MAX_AUTO_RATE_WAIT_MS
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil

/** Allowlist from the Gemini Developer API Free Tier, not a promise of quota or price for a given key. */
internal enum class GeminiDubModel(val id: String, val trial: Boolean = false) {
    TRANSCRIBE("gemini-3.5-transcribe"), DIRECT("gemini-3.8-flash"), SPEAK("gemini-3.8-flash-tts"),
    DIRECT_LITE("gemini-3.5-flash-lite"), SPEAK_LITE("gemini-3.8-flash-lite-tts"), 
    // Older previews: Google lists 17 Nov 2026 only as the EARLIEST possible shutdown, and this account may get 404s. Used only after
    // ExtraModels proved one real request works (a separate voice quota, so extra lines a day).
    SPEAK_31("gemini-3.1-flash-tts-preview", trial = true), SPEAK_25("gemini-2.5-flash-preview-tts", trial = true),
    DIRECT_36("gemini-3.6-flash");

    companion object { val live: List<GeminiDubModel> = entries.filterNot { it.trial } }
}

internal enum class GeminiTask(val primary: GeminiDubModel, val alternate: GeminiDubModel, val extra: GeminiDubModel? = null) {
    SPEAKERS(GeminiDubModel.TRANSCRIBE, GeminiDubModel.DIRECT_LITE),
    SCENE(GeminiDubModel.DIRECT, GeminiDubModel.DIRECT_LITE, GeminiDubModel.DIRECT_36),
    SPEECH(GeminiDubModel.SPEAK, GeminiDubModel.SPEAK_LITE),
}

/** Server-side hiccups (overloaded / unavailable / gateway). Not a quota problem, so they never wait for a reset. */
internal fun GeminiHttpFailure.isTransient(): Boolean = issue == DubIssue.GEMINI_SERVICE && status in TRANSIENT_STATUSES
private val TRANSIENT_STATUSES = setOf(500, 502, 503, 504)

internal enum class GeminiQuotaKind { SHORT, DAILY, ZERO, PROJECT, UNKNOWN }
internal data class GeminiQuota(val kind: GeminiQuotaKind, val projectWide: Boolean, val waitMs: Long?, val rpm: Int?,
                                /** The quota id Google named (for the lane's "last error" line; never a key). */
                                val quotaId: String? = null, val quotaValue: Long? = null)

internal class GeminiHttpFailure(
    issue: DubIssue, line: Int?, val model: GeminiDubModel, val status: Int,
    val quota: GeminiQuota? = null, val retryAfterMs: Long? = null,
) : DubFailure(issue, line)

private const val RETRY_MARGIN_MS = 250L
private val retryDuration = Regex("[0-9]{1,20}(?:\\.[0-9]{1,9})?s")
internal fun JSONArray?.geminiObjects(): List<JSONObject> = if (this == null) emptyList() else
    (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONArray?.geminiErrorReasons(): List<String> = geminiObjects()
    .filter { row -> row.optString("@type").let { it.isEmpty() || it == "type.googleapis.com/google.rpc.ErrorInfo" } }
    .map { it.optString("reason") }

private val projectReasons = setOf("BILLING_DISABLED", "SPEND_LIMIT_EXCEEDED", "ACCOUNT_QUOTA_EXCEEDED")

/** Only typed fields influence retries. No server messages, key material or quota dimension values are displayed. */
internal fun geminiQuota(details: JSONArray?, headerWaitMs: Long?): GeminiQuota {
    val entries = details.geminiObjects()
    val quotas = entries.filter { it.optString("@type") == "type.googleapis.com/google.rpc.QuotaFailure" }
        .flatMap { it.optJSONArray("violations").geminiObjects() }
    fun JSONObject.limitId() = optString("quotaId").ifBlank { optString("quotaMetric") }
        .lowercase().filter(Char::isLetterOrDigit)
    val accountCap = quotas.any { "spend" in it.limitId() || "billing" in it.limitId() } ||
        details.geminiErrorReasons().any { it in projectReasons }
    val projectWide = accountCap || quotas.any { row ->
        val id = row.limitId()
        "perproject" in id && "permodel" !in id && row.optJSONObject("quotaDimensions")?.has("model") != true
    }
    val kind = when {
        accountCap -> GeminiQuotaKind.PROJECT
        quotas.any { it.optString("quotaValue").toLongOrNull() == 0L } -> GeminiQuotaKind.ZERO
        quotas.any { "perday" in it.limitId() || "daily" in it.limitId() } -> GeminiQuotaKind.DAILY
        quotas.any { "perminute" in it.limitId() || "persecond" in it.limitId() } -> GeminiQuotaKind.SHORT
        else -> GeminiQuotaKind.UNKNOWN
    }
    val advertised = entries.filter { it.optString("@type") == "type.googleapis.com/google.rpc.RetryInfo" }
        .mapNotNull { row ->
            row.optString("retryDelay").takeIf(retryDuration::matches)?.dropLast(1)?.toDoubleOrNull()
                ?.let { ceil(it * 1000).toLong() }
        }.maxOrNull()
    val waitMs = listOfNotNull(advertised, headerWaitMs).maxOrNull()
    val rpm = quotas.filter { "request" in it.limitId() && "perminute" in it.limitId() }
        .mapNotNull { it.optString("quotaValue").toIntOrNull()?.takeIf { n -> n in 1..60_000 } }.minOrNull()
    val named = quotas.firstOrNull { it.optString("quotaId").isNotBlank() }
    return GeminiQuota(kind, projectWide, waitMs, rpm, named?.optString("quotaId")?.take(80),
        quotas.firstNotNullOfOrNull { it.optString("quotaValue").toLongOrNull() })
}

internal sealed interface GeminiRoutingEvent {
    /** [untilMs] is wall-clock time when the wait ends, so the UI can show a live countdown. */
    data class Waiting(val task: GeminiTask, val model: GeminiDubModel, val seconds: Int,
                       val keyIndex: Int = 0, val keyCount: Int = 1, val untilMs: Long = 0L) : GeminiRoutingEvent
    data class Switched(val task: GeminiTask, val alternate: GeminiDubModel) : GeminiRoutingEvent
    /** The servers are busy (503 and friends): a short backoff, then the same request is retried. */
    data class Overloaded(val task: GeminiTask, val model: GeminiDubModel, val key: Int, val keyCount: Int) : GeminiRoutingEvent
    /** This key reached its limit; the next one continues from the same request. */
    data class KeySwitched(val task: GeminiTask, val from: Int, val to: Int, val keyCount: Int) : GeminiRoutingEvent
}

private const val MAX_RATE_RETRIES = 4
private const val MAX_TRANSIENT_RETRIES = 2
private val TRANSIENT_BACKOFF_MS = longArrayOf(2_000L, 6_000L)
private const val TRANSIENT_PIN_MS = 5 * 60_000L

/**
 * One router per open dubbing sheet; renders are serial.
 * - Spaces requests by [basePaceMs] (about 12-13 per minute at 4.5 s) per key and model.
 * - A per-minute 429 waits (60 s unless Google says otherwise, growing up to 2 min) and retries the same request.
 * - A daily/zero/project limit never waits: the key is parked until its reset and the next key takes over.
 * - Only when no key is left does the original limit failure reach the caller (who may fall back to Groq).
 */
internal class GeminiDubRouter(
    private val allowAlternate: Boolean,
    private val update: suspend (GeminiRoutingEvent?) -> Unit = {},
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pool: GeminiKeyPool = GeminiKeyPool(listOf("gemini")),
    private val basePaceMs: Long = 0L,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val route: suspend (GeminiTask, GeminiDubModel, Int, Int) -> Unit = { _, _, _, _ -> },
) {
    private val selected = mutableMapOf<Pair<Int, GeminiTask>, GeminiDubModel>()
    /** A model picked only because the primary was overloaded is forgotten after a few minutes, so we return to it. */
    private val selectedUntil = mutableMapOf<Pair<Int, GeminiTask>, Long>()
    private val spacing = mutableMapOf<Pair<Int, GeminiDubModel>, Long>()
    private val lastRequest = mutableMapOf<Pair<Int, GeminiDubModel>, Long>()
    private val preferred = mutableMapOf<GeminiTask, Int>()
    private val reported = mutableMapOf<GeminiTask, Pair<Int, GeminiDubModel>>()

    suspend fun <T> run(task: GeminiTask, request: suspend (GeminiDubModel) -> T): T = runKeyed(task) { model, _ -> request(model) }

    suspend fun <T> runKeyed(task: GeminiTask, request: suspend (GeminiDubModel, Int) -> T): T {
        var lastFailure: GeminiHttpFailure? = null
        var key = pool.pick(task, preferred[task] ?: 0)
        val overloadedKeys = mutableSetOf<Int>()
        while (true) {
            if (key == null) throw lastFailure ?: allParked(task)
            preferred[task] = key
            try { return withKey(task, key, request) }
            catch (e: GeminiHttpFailure) {
                if (e.isTransient()) {
                    // Every model on this key is busy: try the next key from the same request before giving up on it.
                    overloadedKeys += key
                    lastFailure = e
                    val next = (1 until pool.size).map { (key + it) % pool.size }
                        .firstOrNull { it !in overloadedKeys && pool.isAvailable(it, task) } ?: throw e
                    currentCoroutineContext().ensureActive()
                    update(GeminiRoutingEvent.KeySwitched(task, key, next, pool.size))
                    key = next
                    continue
                }
                val badKey = e.issue == DubIssue.GEMINI_KEY_REJECTED || e.issue == DubIssue.GEMINI_AUTH
                val limited = e.issue == DubIssue.GEMINI_LIMIT && e.status == 429
                if (!limited && !(badKey && pool.hasOther(key, task))) throw e
                lastFailure = e
                val now = wallClock()
                val untilMs = when {
                    badKey -> now + GeminiRest.BAD_KEY_MS
                    e.quota?.kind in setOf(GeminiQuotaKind.DAILY, GeminiQuotaKind.ZERO, GeminiQuotaKind.PROJECT) -> nextGeminiDailyReset(now)
                    else -> now + maxOf(GeminiRest.UNKNOWN_LIMIT_MS, e.quota?.waitMs ?: 0L)
                }
                pool.park(key, task, untilMs)
                val next = pool.pick(task, key + 1) ?: throw e
                currentCoroutineContext().ensureActive()
                update(GeminiRoutingEvent.KeySwitched(task, key, next, pool.size))
                key = next
            }
        }
    }

    private fun allParked(task: GeminiTask) = GeminiHttpFailure(DubIssue.GEMINI_LIMIT, null, task.primary, 429,
        GeminiQuota(GeminiQuotaKind.DAILY, false, pool.soonestRetryMs(task), null))

    private fun pinned(key: Int, task: GeminiTask): GeminiDubModel? {
        val id = key to task
        val until = selectedUntil[id]
        if (until != null && until <= wallClock()) { selected.remove(id); selectedUntil.remove(id); return null }
        return selected[id]
    }

    private suspend fun <T> withKey(task: GeminiTask, key: Int, request: suspend (GeminiDubModel, Int) -> T): T {
        val chain = listOfNotNull(task.primary, task.alternate, task.extra)
        var index = chain.indexOf(pinned(key, task) ?: task.primary).coerceAtLeast(0)
        while (true) {
            val model = chain[index]
            try {
                return attempt(task, model, key, request).also { if (index > 0 && selected[key to task] != model) pin(key, task, model, null) }
            } catch (e: GeminiHttpFailure) {
                // Don't mask billing, blocked content, authentication, invalid output or an ambiguous network failure.
                val transient = e.isTransient()
                val eligible = when (e.issue) {
                    DubIssue.GEMINI_MODEL -> e.status == 404
                    DubIssue.GEMINI_SERVICE -> transient
                    DubIssue.GEMINI_LIMIT -> e.status == 429 && e.quota?.projectWide == false
                    else -> false
                }
                // A busy server (503) is not a quota matter: always try the next model for scene analysis and speech.
                // Speaker analysis stays opt-in because the alternate only estimates speakers.
                val allowed = allowAlternate || (transient && task != GeminiTask.SPEAKERS)
                // The extra model is only worth trying when the server is busy, never for a spent quota.
                val next = chain.getOrNull(index + 1)?.takeIf { it != task.extra || transient }
                if (!allowed || !eligible || next == null) throw e
                currentCoroutineContext().ensureActive()
                update(GeminiRoutingEvent.Switched(task, next))
                // Pin a working model for this stage so the next cue/part doesn't re-hit an exhausted one.
                if (!transient) pin(key, task, next, null) else pin(key, task, next, wallClock() + TRANSIENT_PIN_MS)
                index++
            }
        }
    }

    private fun pin(key: Int, task: GeminiTask, model: GeminiDubModel, untilMs: Long?) {
        selected[key to task] = model
        if (untilMs == null) selectedUntil.remove(key to task) else selectedUntil[key to task] = untilMs
    }

    private suspend fun <T> attempt(task: GeminiTask, model: GeminiDubModel, key: Int,
                                    request: suspend (GeminiDubModel, Int) -> T): T {
        val lane = key to model
        suspend fun send(waitMs: Long): T {
            currentCoroutineContext().ensureActive()
            val interval = maxOf(spacing[lane] ?: 0L, basePaceMs)
            val paced = lastRequest[lane]?.let { interval - (clock() - it).coerceAtLeast(0) } ?: 0L
            val wait = maxOf(waitMs, paced)
            if (wait > 0) {
                // Routine pacing is silent; only a real rate-limit (or a long) wait is shown with a countdown.
                val visible = waitMs > paced || wait >= 10_000
                if (visible) update(GeminiRoutingEvent.Waiting(task, model, ((wait + 999) / 1000).toInt(), key, pool.size, wallClock() + wait))
                pause(wait)
                currentCoroutineContext().ensureActive()
                if (visible) update(null)
            }
            if (reported[task] != lane) { reported[task] = lane; route(task, model, key, pool.size) }
            lastRequest[lane] = clock()
            return request(model, key)
        }
        var retries = 0
        var waitMs = 0L
        var busyRetries = 0
        while (true) {
            try { return send(waitMs) }
            catch (e: GeminiHttpFailure) {
                if (e.isTransient()) {
                    // Overloaded server: back off briefly and retry, then let the caller move to another model/key.
                    if (busyRetries >= MAX_TRANSIENT_RETRIES) throw e
                    update(GeminiRoutingEvent.Overloaded(task, model, key, pool.size))
                    waitMs = maxOf(TRANSIENT_BACKOFF_MS[busyRetries], (e.retryAfterMs ?: 0L).coerceAtMost(30_000L))
                    busyRetries++
                    continue
                }
                val quota = e.quota
                val overloaded = e.issue == DubIssue.GEMINI_SERVICE && e.status == 503
                val advertised = when {
                    overloaded -> e.retryAfterMs
                    quota?.kind == GeminiQuotaKind.SHORT -> quota.waitMs ?: DEFAULT_RATE_WAIT_MS
                    // A bare 429 with no detail: it may be per-minute, so wait the default minute once before giving up on it.
                    quota?.kind == GeminiQuotaKind.UNKNOWN -> quota.waitMs ?: DEFAULT_RATE_WAIT_MS
                    else -> null // A daily, zero, or billing quota can also carry a misleading short retry hint.
                } ?: throw e
                if (advertised > MAX_AUTO_RATE_WAIT_MS) throw e
                val allowed = if (quota?.kind == GeminiQuotaKind.SHORT) MAX_RATE_RETRIES else 1
                if (retries >= allowed) throw e
                // Learn a pace only from an explicit requests/minute limit, not a token quota or a guessed tier.
                quota?.rpm?.let { rpm -> spacing[lane] = maxOf(spacing[lane] ?: 0L, (60_000L + rpm - 1) / rpm + RETRY_MARGIN_MS) }
                val base = advertised.coerceAtLeast(1_000) + RETRY_MARGIN_MS
                waitMs = (base * Math.pow(1.5, retries.toDouble())).toLong().coerceAtMost(MAX_AUTO_RATE_WAIT_MS)
                retries++
            }
        }
    }
}
