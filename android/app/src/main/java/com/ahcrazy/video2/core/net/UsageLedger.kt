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
    private val notes = HashMap<String, String>()   // "STAGE|key|model" -> last error reason (short, never a key)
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
            JSONObject(p.getString("notes", "{}") ?: "{}").let { o -> o.keys().forEach { k -> notes[k] = o.optString(k) } }
        }
        rollover()
    }

    private fun rollover() {
        val t = today()
        if (day != t) { counts.clear(); notes.clear(); day = t }
        val n = now()
        parked.entries.removeAll { it.value <= n }
    }

    private fun save() {
        val p = prefs ?: return
        val c = JSONObject().also { o -> counts.forEach { (k, v) -> o.put(k, org.json.JSONArray(v.toList())) } }
        val q = JSONObject().also { o -> parked.forEach { (k, v) -> o.put(k, v) } }
        p.edit().putString("day", day).putString("counts", c.toString()).putString("parked", q.toString())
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
        rollover(); notes["${stage.name}|$key|$model"] = note.replace(Regex("\\s+"), " ").take(140); save()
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

    fun stageAtLimit(stage: UsageStage): Boolean = stageLimit(stage).let { it > 0 && stageTotal(stage) >= it }
    fun laneAtLimit(stage: UsageStage, key: String, model: String): Boolean =
        laneLimit(stage).let { it > 0 && laneCount(stage, key, model) >= it }

    // ---- shared knowledge of exhausted key+model pairs ----
    /** Parks [model] on [key] and on every key of the same project, for every stage. */
    fun parkModel(key: String, model: String, untilMs: Long) = synchronized(lock) {
        rollover()
        (peers(key) + key).distinct().forEach { parked["$it|$model"] = maxOf(parked["$it|$model"] ?: 0L, untilMs) }
        save()
    }

    fun isModelParked(key: String, model: String): Boolean = synchronized(lock) {
        rollover(); (parked["$key|$model"] ?: 0L) > now()
    }

    fun parkedPairs(): List<Triple<String, String, Long>> = synchronized(lock) {
        rollover(); parked.map { (k, v) -> Triple(k.substringBefore('|'), k.substringAfter('|'), v) }.sortedBy { it.first }
    }

    fun clearToday() = synchronized(lock) { counts.clear(); parked.clear(); notes.clear(); save() }
}

/** The app-wide ledger; null in unit tests, where recording and limits are skipped. */
object UsageLedgers { @Volatile var shared: UsageLedger? = null }

/** "gemini-3f2a9c1b" (slot plus key digest) or "gemini2" → "gemini2". */
internal fun usageKey(slot: String): String = slot.substringBefore('-')
