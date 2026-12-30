package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.net.GeminiRefusal
import com.ahcrazy.video2.core.net.ModelBench
import com.ahcrazy.video2.core.net.UsageLedger
import com.ahcrazy.video2.core.net.UsageLedgers
import com.ahcrazy.video2.core.net.UsageOutcome
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.core.net.usageKey
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.data.dubbing.GeminiRest
import com.ahcrazy.video2.data.dubbing.GeminiQuotaKind
import com.ahcrazy.video2.data.dubbing.geminiQuota
import com.ahcrazy.video2.data.dubbing.nextGeminiDailyReset
import com.ahcrazy.video2.core.tasks.GeminiRequestGate
import org.json.JSONArray
import org.json.JSONObject

/** One try against Gemini: the reply text, or an HTTP failure ([status] 0 means a network error or timeout). */
sealed interface GeminiAttempt {
    data class Text(val value: String) : GeminiAttempt
    data class Error(val status: Int, val body: String = "", val retryAfterMs: Long? = null) : GeminiAttempt {
        /** Google answered 200 but its content filter refused this text (see [GeminiRefusal]): not a fault of the model or the key. */
        val blocked: Boolean get() = status == 0 && body.startsWith(GeminiAttempt.BLOCKED_PREFIX)
    }
    companion object {
        const val BLOCKED_PREFIX = "blocked:"
        /** The filter's refusal, with its own word for it ([code], e.g. PROHIBITED_CONTENT). */
        fun refused(code: String) = Error(0, "$BLOCKED_PREFIX $code")
    }
}

data class GeminiReply(val text: String, val model: String)

/** What the router is doing right now, for the job card. Key numbers are 1-based. */
sealed interface GeminiTranslateEvent {
    data class Using(val key: Int, val keyCount: Int, val model: String) : GeminiTranslateEvent
    data class Waiting(val seconds: Int, val key: Int, val keyCount: Int, val model: String, val busy: Boolean,
        val reason: TaskWait = if (busy) TaskWait.BUSY else TaskWait.LIMIT) : GeminiTranslateEvent
    data class Rotated(val key: Int, val keyCount: Int, val model: String) : GeminiTranslateEvent
    /** One try failed for a reason other than a limit; [note] is a short, key-free hint (status and a few words). */
    data class Failed(val key: Int, val model: String, val note: String) : GeminiTranslateEvent
    /** Every key and model is out of daily quota; the caller may use another provider. */
    data object Exhausted : GeminiTranslateEvent
}

/** Every Gemini key and model is parked (daily quota or a rejected key). Only now is another provider acceptable. */
class GeminiExhaustedException(val retryInMs: Long?, message: String = "حصة جمناي خلصت لكل المفاتيح") : IllegalStateException(message)

/**
 * Gemini kept failing (overloaded or unreachable) well past the waits; progress is saved and a retry resumes.
 * [detail] is the last failure in plain words (status and a few words of Google's message, never a key), shown on the job card.
 */
class GeminiUnavailableException(val detail: String? = null) :
    IllegalStateException("جمناي مش بيرد دلوقتي" + (detail?.takeIf { it.isNotBlank() }?.let { " (آخر رد: $it)" } ?: "") + " — الترجمة محفوظة وتكمل من نفس المكان")

/**
 * Google's content filter refused this text ([code] is its reason). The same text is not sent to another Gemini model or key: the
 * caller leaves it out or, when the user chose so, gives it to another provider. [other] = why those did not take it either.
 */
class GeminiRefusedException(val code: String, val other: String? = null) :
    IllegalStateException("جمناي رفض النص ده بسبب فلتر المحتوى عند جوجل ($code)")

private const val MARGIN_MS = 500L
internal const val GEMINI_TRANSLATE_PACE_MS = 6_500L
private const val MAX_TRANSIENT = 14
// Patient mode (the main translation): after this many transient failures in a row for one request every further try waits first,
// 5 s more each time up to 45 s, so a Google hiccup of a few minutes does not use up all the tries in the first minute.
private const val PATIENT_AFTER = 3
private const val PATIENT_STEP_MS = 5_000L
private const val PATIENT_MAX_MS = 45_000L
// Patient mode: once one request gave up on Gemini, the other requests of the same job do not spend their own minutes on it.
private const val DOWN_REST_MS = 5 * 60_000L
private const val OTHER_REFUSAL_REST_MS = 10 * 60_000L
// A bare "Resource exhausted" is usually a per-minute token/request limit hit by the parallel workers, not a spent day:
// it needs a longer streak and only a short rest, and a run where every lane rests briefly waits instead of giving up.
private const val BARE_STREAK = 6
private const val BARE_REST_MS = 4 * 60_000L
private const val MODEL_GONE_REST_MS = 12 * 3_600_000L
private const val MAX_WAIT_ALL_PARKED_MS = 35 * 60_000L

/**
 * Blocking router for subtitle translation, shared by the parallel batch workers. It reuses the dubbing [GeminiKeyPool]:
 * - A daily/zero/billing 429 parks that key+model until the Pacific-time reset and the next key takes over.
 * - A per-minute 429 cools only that key+model for about a minute (what Google says, else 60 s); the request is
 *   retried from the same batch on another key/model, or after a visible countdown when everything is cooling.
 * - 500/502/503/504 and network drops back off briefly (4 s, 8 s ... up to 60 s) and rotate the same way.
 * - A rejected key is parked for an hour. Only when every key and model is parked does [GeminiExhaustedException] escape.
 * - A text Google's content filter refuses ends that request at once with [GeminiRefusedException]; no key or model rests for it.
 */
class GeminiTranslateRouter internal constructor(
    private val secrets: List<String>,
    private val models: List<String>,
    private val pool: GeminiKeyPool,
    private val paceMs: Long = GEMINI_TRANSLATE_PACE_MS,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val check: () -> Unit = {},
    private val onEvent: (GeminiTranslateEvent) -> Unit = {},
    /** Which part of the app this router serves, for the usage screen and the user's limits. */
    private val stage: UsageStage = UsageStage.TRANSLATE,
    private val ledger: () -> UsageLedger? = { UsageLedgers.shared },
    /** true: each request starts at the next key (round-robin), so every project's daily quota wears evenly and parallel workers use different projects. */
    private val spread: Boolean = false,
    private val send: (secret: String, model: String, system: String, user: String) -> GeminiAttempt,
    /** An optional step (proofreading) must not sit in long waits: a wait longer than this gives up with [GeminiUnavailableException]. */
    private val maxWaitMs: Long = Long.MAX_VALUE,
    /** true: waits with a visible countdown between tries once a request failed transiently three times in a row (see [PATIENT_AFTER]). */
    private val patient: Boolean = false,
    /** Models that keep failing wait at the end of the line instead of costing a try on every key (see [ModelBench]). */
    private val bench: ModelBench = ModelBench(),
    private val requestGate: GeminiRequestGate? = null,
) {
    private val lock = Any()
    private val cooling = HashMap<Pair<Int, String>, Long>()
    private val nextSlot = HashMap<Pair<Int, String>, Long>()
    private val streak = HashMap<Pair<Int, String>, Int>()
    private val busyLanes = HashSet<Pair<Int, String>>()
    private var preferred = 0
    private var lastUsed: Pair<Int, String>? = null
    @Volatile private var downUntil = 0L
    @Volatile private var downNote: String? = null

    val keyCount: Int get() = secrets.size

    /** Distinct Google projects behind the keys: keys of one project share a quota, so they are one lane of real capacity. */
    val projectCount: Int get() = secrets.indices.map { k -> peerKeys(k).min() }.distinct().size.coerceAtLeast(1)
    val hasKeys: Boolean get() = secrets.isNotEmpty() && models.isNotEmpty()

    private fun slotKey(k: Int): String = usageKey(pool.slots.getOrElse(k) { "gemini${k + 1}" })

    /** Keys of the same Google project share one quota per model, so they cool down and pace together. */
    private fun peerKeys(k: Int): List<Int> {
        val mine = ledger()?.peers?.invoke(slotKey(k)) ?: return listOf(k)
        return secrets.indices.filter { it == k || slotKey(it) in mine }
    }

    /** Not parked here or by any other stage, and under the user's per-key limit. */
    private fun usable(k: Int, m: String): Boolean {
        if (!pool.isLaneAvailable(k, m)) return false
        val l = ledger() ?: return true
        return !l.isModelParked(slotKey(k), m) && !l.laneAtLimit(stage, slotKey(k), m)
    }

    /** A spent daily quota: every key of the project, every stage. */
    @Volatile private var parkWhy = "quota"
    private fun parkQuota(k: Int, m: String, untilMs: Long, why: String = "quota") {
        parkWhy = why
        peerKeys(k).forEach { pool.parkLane(it, m, untilMs) }
        ledger()?.parkModel(slotKey(k), m, untilMs, parkWhy)
    }

    private fun coolPeers(k: Int, m: String, untilMs: Long) = peerKeys(k).forEach { cooling[it to m] = untilMs }

    private class Pick(val key: Int, val model: String, val readyAt: Long)

    private fun pick(skip: Set<String> = emptySet()): Pick? = synchronized(lock) {
        val now = wallClock()
        // Strongest model first, on every key that still has its quota, and only then the next (weaker) model: a model that
        // rests (daily limit, 404) simply drops out of the list, and it is first again as soon as its rest ends (the reset).
        // A model that keeps failing today (by the ledger's own counts) is tried after the ones that work; others keep their order.
        val ordered = models.filter { it !in skip }.let { ms ->
            val l = ledger() ?: return@let ms
            ms.filterNot { l.modelFailing(stage, it) } + ms.filter { l.modelFailing(stage, it) }
        }
        // A model on the bench (it keeps failing) is only used when no other model has a lane left: the others are waited for
        // (pacing, a minute's rest) instead of the request spilling onto the model that fails.
        val fresh = ordered.filterNot { bench.isBenched(it) }
        val chosen = if (fresh.any { m -> secrets.indices.any { k -> usable(k, m) } }) fresh else ordered
        val candidates = chosen.flatMap { m -> secrets.indices.map { off -> ((preferred + off) % secrets.size) to m } }
            .filter { (k, m) -> usable(k, m) }
        if (candidates.isEmpty()) return null
        val ready = candidates.associateWith { maxOf(cooling[it] ?: 0L, nextSlot[it] ?: 0L) }
        val (lane, at) = ready.entries.firstOrNull { it.value <= now }?.toPair() ?: ready.entries.minBy { it.value }.toPair()
        peerKeys(lane.first).forEach { nextSlot[it to lane.second] = maxOf(at, now) + paceMs }
        if (spread) preferred = (lane.first + 1) % secrets.size
        Pick(lane.first, lane.second, at)
    }

    private fun exhausted(): Nothing {
        onEvent(GeminiTranslateEvent.Exhausted)
        throw GeminiExhaustedException(pool.soonestLaneRetryMs(models))
    }

    fun run(system: String, user: String): GeminiReply = runWith { secret, model -> send(secret, model, system, user) }

    /** Same rotation, parking and waiting, for a request the caller builds itself (audio transcription). */
    fun runWith(maxFailuresPerModel: Int = Int.MAX_VALUE, call: (secret: String, model: String) -> GeminiAttempt): GeminiReply {
        var transient = 0
        var lastNote: String? = null
        // A model that failed this request [maxFailuresPerModel] times (on any keys) is left for the next model, so a
        // model that cannot do this request does not keep every key busy.
        val failures = HashMap<String, Int>()
        while (true) {
            check()
            if (patient && wallClock() < downUntil) throw GeminiUnavailableException(downNote)
            ledger()?.takeIf { it.stageAtLimit(stage) }?.let {
                throw GeminiExhaustedException(null, "وصلت للحد اليومي اللي حددته لـ${stage.ar} (${it.stageLimit(stage)} طلب)")
            }
            if (patient && transient >= PATIENT_AFTER) patientPause(transient, lastNote)
            val skip = failures.filterValues { it >= maxFailuresPerModel }.keys
            val pick = pick(skip) ?: if (skip.isNotEmpty()) throw GeminiUnavailableException(lastNote) else {
                // Every lane rests, but the soonest one comes back within minutes: wait for it (visible countdown) instead of stopping.
                val back = pool.soonestLaneRetryMs(models)
                if (back == null || back > MAX_WAIT_ALL_PARKED_MS || back > maxWaitMs) exhausted()
                val until = wallClock() + back + MARGIN_MS
                while (wallClock() < until) {
                    check()
                    onEvent(GeminiTranslateEvent.Waiting(((until - wallClock() + 999) / 1000).toInt().coerceAtLeast(1), 1, keyCount, models.first(), busy = false, reason = TaskWait.PARKED))
                    sleep(1_000L)
                }
                continue
            }
            waitUntil(pick)
            val lane = pick.key to pick.model
            // Reported on every request, so the card always shows the key and model that is working right now.
            val first = lastUsed == null
            val changed = lastUsed != lane
            lastUsed = lane
            onEvent(if (!first && changed) GeminiTranslateEvent.Rotated(pick.key + 1, keyCount, pick.model)
                else GeminiTranslateEvent.Using(pick.key + 1, keyCount, pick.model))
            check()
            val budget = ledger()
            val slot = slotKey(pick.key)
            val gate = requestGate
            var ticket: GeminiRequestGate.Ticket? = null
            var reserved = false
            var cooldown = 0L
            var outcome: UsageOutcome? = null
            val reply = try {
                if (gate != null) {
                    val peers = (budget?.peers?.invoke(slot).orEmpty() + slot).toSet()
                    val start = System.nanoTime()
                    var shown = false
                    while (ticket == null) {
                        check()
                        if (!usable(pick.key, pick.model)) break
                        ticket = gate.tryEnter(peers, pick.model, voice = false, spacingMs = paceMs)
                        if (ticket == null) {
                            if ((System.nanoTime() - start) / 1_000_000 >= maxWaitMs) throw GeminiUnavailableException("shared request queue")
                            if (!shown) {
                                onEvent(GeminiTranslateEvent.Waiting(1, pick.key + 1, keyCount, pick.model, busy = false, reason = TaskWait.PACING))
                                shown = true
                            }
                            sleep(250L)
                        }
                    }
                    if (ticket == null) continue
                    if (shown) onEvent(GeminiTranslateEvent.Using(pick.key + 1, keyCount, pick.model))
                }
                check()
                if (gate != null && !usable(pick.key, pick.model)) continue
                if (budget != null) {
                    if (!budget.reserve(stage, slot, pick.model)) continue
                    reserved = true
                }
                call(secrets[pick.key], pick.model).also { result ->
                    outcome = when {
                        result is GeminiAttempt.Text || (result as? GeminiAttempt.Error)?.blocked == true -> UsageOutcome.OK
                        (result as? GeminiAttempt.Error)?.status == 429 -> UsageOutcome.LIMITED
                        else -> UsageOutcome.ERROR
                    }
                    if (result is GeminiAttempt.Error && result.status == 429 && gate != null) {
                        val quota = geminiQuota(errorDetails(result.body), result.retryAfterMs)
                        if (quota.kind == GeminiQuotaKind.SHORT)
                            cooldown = (quota.waitMs ?: result.retryAfterMs ?: 60_000L) + MARGIN_MS
                    }
                }
            } finally {
                try { if (reserved) budget?.settle(stage, slot, pick.model, outcome) }
                finally { ticket?.let { gate?.leave(it, cooldown) } }
            }
            val refused = (reply as? GeminiAttempt.Error)?.blocked == true
            (reply as? GeminiAttempt.Error)?.let { ledger()?.noteError(stage, slotKey(pick.key), pick.model, errorNote(it)) }
            when (val r = reply) {
                is GeminiAttempt.Text -> {
                    synchronized(lock) { streak.remove(lane); busyLanes.remove(lane); if (!spread) preferred = pick.key }
                    bench.success(pick.model)
                    return GeminiReply(r.value, pick.model)
                }
                is GeminiAttempt.Error -> {
                    if (refused) {
                        synchronized(lock) { streak.remove(lane); busyLanes.remove(lane) }
                        throw GeminiRefusedException(r.body.removePrefix(GeminiAttempt.BLOCKED_PREFIX).trim())
                    }
                    failures.merge(pick.model, 1, Int::plus)
                    lastNote = errorNote(r)
                    if (failsTheModel(r) && bench.strike(pick.model))
                        DiagLog.log("models", "gemini/${pick.model} benched for ${bench.minutesLeft(pick.model)} min after ${ModelBench.STRIKES} failures in a row (last: $lastNote)")
                    onEvent(GeminiTranslateEvent.Failed(pick.key + 1, pick.model, lastNote))
                    when (handle(pick, r)) {
                        Outcome.TRANSIENT -> if (++transient > MAX_TRANSIENT) {
                            if (patient) { downNote = lastNote; downUntil = wallClock() + DOWN_REST_MS }
                            throw GeminiUnavailableException(lastNote)
                        }
                        else -> {}
                    }
                }
            }
        }
    }

    /** Status and a few plain words from Google's error, never the key or the request. */
    private fun errorNote(r: GeminiAttempt.Error): String {
        val msg = runCatching {
            val root = if (r.body.trimStart().startsWith("[")) JSONArray(r.body).optJSONObject(0) else JSONObject(r.body)
            root?.optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("").ifBlank { r.body }
        val clean = msg.replace(Regex("\\s+"), " ").take(110)
        return if (r.status == 0) clean.ifBlank { "no answer (network or empty reply)" } else "HTTP ${r.status} $clean"
    }

    private enum class Outcome { PARKED, COOLED, TRANSIENT }

    /**
     * A failure that says something about the MODEL (a busy server, no answer, an empty reply, a request it does not accept); a
     * limit, a rejected key or a model that is gone for the account is handled by the parking and is not a strike.
     */
    private fun failsTheModel(r: GeminiAttempt.Error): Boolean = when {
        r.status == 0 || r.status in 500..599 -> true
        r.status == 400 -> !r.body.contains("API key", true)
        else -> r.status == 413 || r.status == 422
    }

    /** The wait before the next try after [failed] transient failures in a row, with the usual countdown on the job card. */
    private fun patientPause(failed: Int, note: String?) {
        val pause = minOf(PATIENT_STEP_MS * (failed - PATIENT_AFTER + 1), PATIENT_MAX_MS)
        if (pause > maxWaitMs) throw GeminiUnavailableException(note)
        val until = wallClock() + pause
        val shown = lastUsed
        while (wallClock() < until) {
            check()
            onEvent(GeminiTranslateEvent.Waiting(((until - wallClock() + 999) / 1000).toInt().coerceAtLeast(1),
                (shown?.first ?: 0) + 1, keyCount, shown?.second ?: models.first(), busy = true))
            sleep(minOf(1_000L, until - wallClock()).coerceAtLeast(1L))
        }
    }

    private fun handle(pick: Pick, r: GeminiAttempt.Error): Outcome {
        val lane = pick.key to pick.model
        val now = wallClock()
        return synchronized(lock) {
            val n = (streak[lane] ?: 0) + 1
            streak[lane] = n
            fun parkKey(untilMs: Long) = models.forEach { parkQuota(pick.key, it, untilMs, "project") }
            fun parkRejectedKey(untilMs: Long) = models.forEach { pool.parkLane(pick.key, it, untilMs) }
            when {
                r.status == 429 -> {
                    val q = geminiQuota(errorDetails(r.body), r.retryAfterMs)
                    val textDaily = r.body.contains("PerDay", true) || r.body.contains("limit: 0")
                    // A per-minute limit that Google words per project is still only a minute: park a whole day only when it is a day.
                    val shortOnly = q.kind == GeminiQuotaKind.SHORT || q.kind == GeminiQuotaKind.UNKNOWN
                    if ((q.projectWide && !shortOnly) || q.kind == GeminiQuotaKind.PROJECT || r.body.contains("BILLING_DISABLED") || r.body.contains("spend cap", true)) {
                        // Google's ordinary 429 text says "check your plan and billing details" even for a per-minute limit,
                        // so the word "billing" alone must never park a whole key for the day.
                        parkKey(nextGeminiDailyReset(now)); Outcome.PARKED
                    } else if (q.kind == GeminiQuotaKind.DAILY || q.kind == GeminiQuotaKind.ZERO || textDaily) {
                        parkQuota(pick.key, pick.model, nextGeminiDailyReset(now),
                            if (q.kind == GeminiQuotaKind.ZERO || r.body.contains("limit: 0")) "zero" else "daily"); Outcome.PARKED
                    } else if (q.kind == GeminiQuotaKind.UNKNOWN && n >= BARE_STREAK) {
                        // Google's bare "Resource has been exhausted (e.g. check quota)" three times in a row on this key and
                        // model with no success between is a spent quota, not a busy minute: rest it so the others work.
                        parkQuota(pick.key, pick.model, now + BARE_REST_MS, "bare"); Outcome.PARKED
                    } else {
                        // A per-minute limit, or a bare 429 that may be one: wait about a minute, a bit longer if it repeats.
                        val base = (q.waitMs ?: r.retryAfterMs ?: 60_000L).coerceAtLeast(1_000L) + MARGIN_MS
                        busyLanes -= lane
                        coolPeers(pick.key, pick.model, now + (base * (1.0 + 0.5 * (n - 1).coerceAtMost(2))).toLong().coerceAtMost(150_000L))
                        Outcome.COOLED
                    }
                }
                r.status == 401 || r.status == 403 || (r.status == 400 && r.body.contains("API key", true)) -> {
                    parkRejectedKey(now + GeminiRest.BAD_KEY_MS); Outcome.PARKED
                }
                // A model Google no longer offers (e.g. "no longer available to new users") is gone for the whole account, so
                // every key rests it at once; trying it once per key wasted a request on each of the nine keys.
                r.status == 404 -> {
                    secrets.indices.forEach { k ->
                        pool.parkLane(k, pick.model, now + MODEL_GONE_REST_MS)
                        ledger()?.parkModel(slotKey(k), pick.model, now + MODEL_GONE_REST_MS, "404")
                    }
                    Outcome.PARKED
                }
                r.status == 0 || r.status in 500..599 -> {
                    val back = (4_000L shl (n - 1).coerceAtMost(4)).coerceAtMost(60_000L)
                    cooling[lane] = now + maxOf(back, r.retryAfterMs ?: 0L).coerceAtMost(120_000L)
                    busyLanes += lane
                    Outcome.TRANSIENT
                }
                // Any other refusal (400/413/422...) is this key+model only: rest it for a while and try the next one.
                // Groq is used only after every key and model has been tried, never because one model said no.
                else -> {
                    cooling[lane] = now + OTHER_REFUSAL_REST_MS
                    if (n >= 3) pool.parkLane(pick.key, pick.model, now + OTHER_REFUSAL_REST_MS)
                    Outcome.COOLED
                }
            }
        }
    }

    private fun waitUntil(pick: Pick) {
        while (true) {
            val left = pick.readyAt - wallClock()
            if (left <= 0) return
            if (left > maxWaitMs) throw GeminiUnavailableException()
            check()
            val reason = synchronized(lock) {
                val lane = pick.key to pick.model
                when {
                    (cooling[lane] ?: 0L) <= wallClock() -> TaskWait.PACING
                    lane in busyLanes -> TaskWait.BUSY
                    else -> TaskWait.LIMIT
                }
            }
            onEvent(GeminiTranslateEvent.Waiting(((left + 999) / 1000).toInt(), pick.key + 1, keyCount, pick.model,
                busy = reason == TaskWait.BUSY, reason = reason))
            sleep(left.coerceAtMost(1_000L))
        }
    }

    private fun errorDetails(body: String): JSONArray? = runCatching {
        val root = if (body.trimStart().startsWith("[")) JSONArray(body).optJSONObject(0) else JSONObject(body)
        root?.optJSONObject("error")?.optJSONArray("details")
    }.getOrNull()
}

/** The one line shown on the job card, in Arabic like the rest of the screen. Null clears it. */
internal fun geminiStatusText(ev: GeminiTranslateEvent?, done: Int, total: Int): String? {
    val lines = "خلص $done من $total سطر"
    return when (ev) {
        null -> null
        is GeminiTranslateEvent.Using -> "جمناي · مفتاح ${ev.key} من ${ev.keyCount} · ${ev.model} · $lines"
        is GeminiTranslateEvent.Rotated -> "جمناي · اتبدّل لمفتاح ${ev.key} من ${ev.keyCount} · ${ev.model} · $lines"
        is GeminiTranslateEvent.Waiting -> ev.description(true) + " · $lines"
        is GeminiTranslateEvent.Failed -> "جمناي · ${ev.model} فشل (${ev.note}) · $lines"
        GeminiTranslateEvent.Exhausted -> "حصة جمناي خلصت على كل المفاتيح · التقدم محفوظ، استنى جمناي أو اختار «كمّل بـ Groq» · $lines"
    }
}
