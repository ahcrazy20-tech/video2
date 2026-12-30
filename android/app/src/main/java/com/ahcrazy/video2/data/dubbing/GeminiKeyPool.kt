package com.ahcrazy.video2.data.dubbing

import java.time.ZoneId
import java.time.ZonedDateTime

/** Next 00:00 in Pacific time, when Google's free-tier daily request quotas reset. */
internal fun nextGeminiDailyReset(nowMs: Long): Long =
    ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), ZoneId.of("America/Los_Angeles"))
        .toLocalDate().plusDays(1).atStartOfDay(ZoneId.of("America/Los_Angeles")).toInstant().toEpochMilli()

/** How long each kind of refusal rests a key or lane. One place for every stage (transcription, translation, dubbing). */
internal object GeminiRest {
    /** A rejected key (401/403/invalid): parked for an hour. */
    const val BAD_KEY_MS = 60 * 60_000L
    /** A limit Google did not explain on a lane that was already retried once. */
    const val UNKNOWN_LIMIT_MS = 10 * 60_000L
    /** Bare "resource exhausted" answers in a row with no success between them... */
    const val BARE_LIMIT_STREAK = 3
    /** ...mean a spent quota: the lane rests this long. */
    const val BARE_LIMIT_MS = 30 * 60_000L
}

/**
 * Several Gemini keys, tried in order. A key that hits a daily limit (per task) is parked until its reset and
 * the remembered state is handed to [persist] so a restart doesn't re-hit an exhausted key.
 * Holds slot ids only (never the secrets themselves).
 */
internal class GeminiKeyPool(
    val slots: List<String>,
    initial: Map<String, Long> = emptyMap(),
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val persist: (Map<String, Long>) -> Unit = {},
    /** One map for the whole app (see [forApp]) so translation, transcription and dubbing rest and wake the same keys. */
    sharedState: MutableMap<String, Long>? = null,
) {
    private val until: MutableMap<String, Long> = sharedState ?: initial.toMutableMap()
    val size: Int get() = slots.size

    private fun tag(index: Int, task: GeminiTask) = "${slots[index]}:${task.name}"
    private fun laneTag(index: Int, lane: String) = "${slots[index]}:$lane"

    /** Lane variants (a lane is any label, such as a model id) so other features share the same parking logic. */
    fun isLaneAvailable(index: Int, lane: String): Boolean = synchronized(until) { (until[laneTag(index, lane)] ?: 0L) <= wallClock() }

    fun parkLane(index: Int, lane: String, untilMs: Long) = parkTag(laneTag(index, lane), untilMs)

    private fun parkTag(tag: String, untilMs: Long) = synchronized(until) {
        until[tag] = maxOf(until[tag] ?: 0L, untilMs)
        val now = wallClock()
        until.entries.removeAll { it.value <= now }
        persist(until.toMap())
    }

    /** Milliseconds until the soonest parked lane of any key is usable again (null if none is parked). */
    fun soonestLaneRetryMs(lanes: List<String>): Long? = synchronized(until) {
        val now = wallClock()
        slots.indices.flatMap { i -> lanes.mapNotNull { until[laneTag(i, it)]?.minus(now)?.takeIf { ms -> ms > 0 } } }.minOrNull()
    }

    fun isAvailable(index: Int, task: GeminiTask): Boolean = synchronized(until) { (until[tag(index, task)] ?: 0L) <= wallClock() }

    /** The first usable key at or after [preferred] (wrapping), or null when every key is parked for this task. */
    fun pick(task: GeminiTask, preferred: Int = 0): Int? {
        if (slots.isEmpty()) return null
        for (offset in slots.indices) {
            val i = (preferred + offset) % slots.size
            if (isAvailable(i, task)) return i
        }
        return null
    }

    fun hasOther(index: Int, task: GeminiTask): Boolean = slots.indices.any { it != index && isAvailable(it, task) }

    fun park(index: Int, task: GeminiTask, untilMs: Long) = parkTag(tag(index, task), untilMs)

    /** Milliseconds until the soonest parked key is usable again for this task (null if none is parked). */
    fun soonestRetryMs(task: GeminiTask): Long? = synchronized(until) {
        val now = wallClock()
        slots.indices.mapNotNull { until[tag(it, task)]?.minus(now)?.takeIf { ms -> ms > 0 } }.minOrNull()
    }

    companion object {
        const val HEALTH_PREFS = "gemini-key-health"
        private var appState: java.util.concurrent.ConcurrentHashMap<String, Long>? = null

        /** Forgets every parked lane held in memory (the "reset and unpark all" button), so it takes effect without a restart. */
        @Synchronized fun forgetAppState() { appState?.let { synchronized(it) { it.clear() } } }

        /** The label a key goes by in the pool: its slot and a short one-way digest (never the key). Same for every stage. */
        fun label(slot: String, key: String): String = "$slot-" + java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray()).take(6).joinToString("") { "%02x".format(it) }

        /**
         * The pool every stage uses for these [slots]. The parked-until state is loaded once and saved to [health] after each
         * change, so a key one stage found exhausted or rejected is skipped by every other stage, and by a restart.
         */
        @Synchronized fun forApp(health: android.content.SharedPreferences, slots: List<String>): GeminiKeyPool {
            val state = appState ?: java.util.concurrent.ConcurrentHashMap<String, Long>().also { map ->
                health.all.forEach { (k, v) -> (v as? Long)?.let { map[k] = it } }
                appState = map
            }
            return GeminiKeyPool(slots, sharedState = state,
                persist = { snapshot -> health.edit().clear().apply { snapshot.forEach { (k, v) -> putLong(k, v) } }.apply() })
        }
    }
}
