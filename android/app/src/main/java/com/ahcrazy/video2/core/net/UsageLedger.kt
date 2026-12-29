package com.ahcrazy.video2.core.net

import android.content.SharedPreferences
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/** The parts of the app that spend Gemini requests, as the usage screen groups them. */
enum class UsageStage(val ar: String, val en: String) {
    TRANSCRIBE("التفريغ", "Transcription"),
    TRANSLATE("الترجمة", "Translation"),
    REVIEW("المراجعة والملاحظات", "Review & notes"),
    DUB_ANALYSIS("تحليل الدبلجة", "Dubbing analysis"),
    TTS("توليد الصوت", "Voice generation"),
}

enum class UsageOutcome { OK, LIMITED, ERROR }

/** One line of the usage screen: today's requests for one stage, key and model. */
data class UsageRow(val stage: UsageStage, val key: String, val model: String, val ok: Int, val limited: Int, val error: Int) {
    val requests: Int get() = ok + limited + error
}

/**
 * Counts today's Gemini requests per stage, key and model (the day rolls over at Google's quota reset, midnight
 * Pacific time), keeps the user's limits, and remembers which key+model pairs are out of daily quota so every stage
 * skips them instead of finding out again. Holds key slot names ("gemini2"), never the keys themselves.
 */
class UsageLedger(private val prefs: SharedPreferences?, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private val counts = HashMap<String, IntArray>() // "STAGE|key|model" -> ok, limited, error
    private val parked = HashMap<String, Long>()     // "key|model" -> until (ms)
    private val parkedWhy = HashMap<String, String>() // "key|model" -> why it rests (short plain words, never a key)
    private val notes = HashMap<String, String>()   // "STAGE|key|model" -> last error reason (short, never a key)
    private val log = ArrayDeque<String>()          // newest last: "epochMs|STAGE|key|model|note"
    private val history = LinkedHashMap<String, Int>() // "yyyy-MM-dd" -> requests that day (finished days only)
    private var day = ""

    /** Slots that share a Google project (so one quota); set by the app from the key tests. */
    @Volatile var peers: (String) -> List<String> = { listOf(it) }

    init { load() }

    private fun today(): String = Instant.ofEpochMilli(now()).atZone(ZoneId.of("America/Los_Angeles")).toLocalDate().toString()

    private fun load() = synchronized(lock) {
        val p = prefs ?: return
        day = p.getString("day", "").orEmpty()
        runCatching {
            JSONObject(p.getString("counts", "{}") ?: "{}").let { o -> o.keys().forEach { k -> o.getJSONArray(k).let { a ->
                counts[k] = intArrayOf(a.optInt(0), a.optInt(1), a.optInt(2)) } } }
            JSONObject(p.getString("parked", "{}") ?: "{}").let { o -> o.keys().forEach { k -> parked[k] = o.optLong(k) } }
            JSONObject(p.getString("parkedWhy", "{}") ?: "{}").let { o -> o.keys().forEach { k -> parkedWhy[k] = o.optString(k) } }
            org.json.JSONArray(p.getString("log", "[]") ?: "[]").let { a -> for (i in 0 until a.length()) log.addLast(a.optString(i)) }
            JSONObject(p.getString("history", "{}") ?: "{}").let { o -> o.keys().forEach { k -> history[k] = o.optInt(k) } }
            JSONObject(p.getString("notes", "{}") ?: "{}").let { o -> o.keys().forEach { k -> notes[k] = o.optString(k) } }
        }
        rollover()
    }

    private fun rollover() {
        val t = today()
        if (day != t) {
            val total = counts.values.sumOf { it[0] + it[1] + it[2] }
            if (day.isNotEmpty() && total > 0) history[day] = total
            while (history.size > 14) history.remove(history.keys.first())
            counts.clear(); notes.clear(); day = t
        }
        val n = now()
        parked.entries.removeAll { it.value <= n }
        parkedWhy.keys.removeAll { it !in parked }
    }

    private fun save() {
        val p = prefs ?: return
        val c = JSONObject().also { o -> counts.forEach { (k, v) -> o.put(k, org.json.JSONArray(v.toList())) } }
        val q = JSONObject().also { o -> parked.forEach { (k, v) -> o.put(k, v) } }
        p.edit().putString("day", day).putString("counts", c.toString()).putString("parked", q.toString())
            .putString("parkedWhy", JSONObject().also { o -> parkedWhy.forEach { (k, v) -> o.put(k, v) } }.toString())
            .putString("log", org.json.JSONArray(log.toList()).toString())
            .putString("history", JSONObject().also { o -> history.forEach { (k, v) -> o.put(k, v) } }.toString())
            .putString("notes", JSONObject().also { o -> notes.forEach { (k, v) -> o.put(k, v) } }.toString()).apply()
    }

    fun record(stage: UsageStage, key: String, model: String, outcome: UsageOutcome) = synchronized(lock) {
        rollover()
        val row = counts.getOrPut("${stage.name}|$key|$model") { IntArray(3) }
        row[outcome.ordinal]++
        save()
    }

    /** Remembers why the last failed request on this lane failed, for the usage screen. */
    fun noteError(stage: UsageStage, key: String, model: String, note: String) = synchronized(lock) {
        rollover()
        val clean = note.replace(Regex("\\s+"), " ").take(140)
        notes["${stage.name}|$key|$model"] = clean
        log.addLast("${now()}|${stage.name}|$key|$model|$clean")
        while (log.size > 60) log.removeFirst()
        save()
    }

    /** Newest first: time, stage, key, model, reason. */
    fun errorLog(): List<List<String>> = synchronized(lock) { log.reversed().map { it.split('|', limit = 5) }.filter { it.size == 5 } }

    /** Finished days (oldest first) and today so far: requests per day. */
    fun dailyTotals(): List<Pair<String, Int>> = synchronized(lock) {
        rollover(); history.map { it.key to it.value } + (day to counts.values.sumOf { it[0] + it[1] + it[2] })
    }

    /** True when [model] keeps failing in [stage] today (at least 4 requests and under 30% succeeded). Used to try it last. */
    fun modelFailing(stage: UsageStage, model: String): Boolean = synchronized(lock) {
        rollover()
        var ok = 0; var all = 0
        counts.forEach { (k, v) -> val p = k.split('|'); if (p[0] == stage.name && p.getOrNull(2) == model) { ok += v[0]; all += v[0] + v[1] + v[2] } }
        all >= 4 && ok * 10 < all * 3
    }
    fun lastError(stage: UsageStage, key: String, model: String): String? = synchronized(lock) { notes["${stage.name}|$key|$model"] }

    fun rows(): List<UsageRow> = synchronized(lock) {
        rollover()
        counts.mapNotNull { (k, v) ->
            val p = k.split('|')
            val stage = UsageStage.entries.firstOrNull { it.name == p[0] } ?: return@mapNotNull null
            UsageRow(stage, p[1], p.getOrElse(2) { "" }, v[0], v[1], v[2])
        }.sortedWith(compareBy({ it.stage.ordinal }, { it.key }, { it.model }))
    }

    fun stageTotal(stage: UsageStage): Int = rows().filter { it.stage == stage }.sumOf { it.requests }
    fun laneCount(stage: UsageStage, key: String, model: String): Int =
        rows().filter { it.stage == stage && it.key == key && it.model == model }.sumOf { it.requests }

    // ---- limits (0 = no limit) ----
    private val limits = HashMap<String, Int>()
    private fun limit(name: String): Int = synchronized(lock) { limits.getOrPut(name) { prefs?.getInt(name, 0) ?: 0 } }
    private fun setLimit(name: String, n: Int) = synchronized(lock) {
        val v = n.coerceIn(0, 100_000); limits[name] = v; prefs?.edit()?.putInt(name, v)?.apply()
    }
    fun stageLimit(stage: UsageStage): Int = limit("limit.stage.${stage.name}")
    fun setStageLimit(stage: UsageStage, n: Int) = setLimit("limit.stage.${stage.name}", n)
    /** Daily requests allowed for one key on one model in one stage. */
    fun laneLimit(stage: UsageStage): Int = limit("limit.lane.${stage.name}")
    fun setLaneLimit(stage: UsageStage, n: Int) = setLimit("limit.lane.${stage.name}", n)

    // Admission and accounting share one lock. Do not hold it during the network call.
    private val pending = mutableMapOf<Triple<UsageStage, String, String>, Int>()
    fun stageAtLimit(stage: UsageStage): Boolean = synchronized(lock) {
        val limit = stageLimit(stage)
        limit > 0 && stageTotal(stage) + pending.entries.sumOf { if (it.key.first == stage) it.value else 0 } >= limit
    }
    fun laneAtLimit(stage: UsageStage, key: String, model: String): Boolean = synchronized(lock) {
        val limit = laneLimit(stage)
        limit > 0 && laneCount(stage, key, model) + (pending[Triple(stage, key, model)] ?: 0) >= limit
    }

    internal fun reserve(stage: UsageStage, key: String, model: String): Boolean = synchronized(lock) {
        if (stageAtLimit(stage) || laneAtLimit(stage, key, model) || isModelParked(key, model)) return false
        val lane = Triple(stage, key, model)
        pending[lane] = (pending[lane] ?: 0) + 1
        true
    }

    internal fun settle(stage: UsageStage, key: String, model: String, outcome: UsageOutcome?) = synchronized(lock) {
        val lane = Triple(stage, key, model)
        val count = pending[lane] ?: return@synchronized
        if (count == 1) pending.remove(lane) else pending[lane] = count - 1
        if (outcome != null) record(stage, key, model, outcome)
    }

    // ---- shared knowledge of exhausted key+model pairs ----
    /** Parks [model] on [key] and on every key of the same project, for every stage. */
    fun parkModel(key: String, model: String, untilMs: Long, why: String = "") = synchronized(lock) {
        rollover()
        (peers(key) + key).distinct().forEach {
            val id = "$it|$model"
            if ((parked[id] ?: 0L) <= untilMs) { parked[id] = untilMs; if (why.isNotEmpty()) parkedWhy[id] = if (it == key) why else "$why (${usageKey(key)})" }
        }
        save()
    }

    /** Why a key+model rests, in plain words ("" when the parking stage did not say). */
    fun parkedReason(key: String, model: String): String = synchronized(lock) { parkedWhy["$key|$model"].orEmpty() }

    fun isModelParked(key: String, model: String): Boolean = synchronized(lock) {
        rollover(); (parked["$key|$model"] ?: 0L) > now()
    }

    fun parkedPairs(): List<Triple<String, String, Long>> = synchronized(lock) {
        rollover(); parked.map { (k, v) -> Triple(k.substringBefore('|'), k.substringAfter('|'), v) }.sortedBy { it.first }
    }

    fun clearToday() = synchronized(lock) { counts.clear(); parked.clear(); parkedWhy.clear(); notes.clear(); log.clear(); save() }
}

/** The app-wide ledger; null in unit tests, where recording and limits are skipped. */
object UsageLedgers { @Volatile var shared: UsageLedger? = null }

/** "gemini-3f2a9c1b" (slot plus key digest) or "gemini2" → "gemini2". */
internal fun usageKey(slot: String): String = slot.substringBefore('-')
