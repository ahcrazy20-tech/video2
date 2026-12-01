package com.ahcrazy.video2.data.dubbing

import java.time.ZoneId
import java.time.ZonedDateTime

/** Next 00:00 in Pacific time, when Google's free-tier daily request quotas reset. */
internal fun nextGeminiDailyReset(nowMs: Long): Long =
    ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), ZoneId.of("America/Los_Angeles"))
        .toLocalDate().plusDays(1).atStartOfDay(ZoneId.of("America/Los_Angeles")).toInstant().toEpochMilli()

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
) {
    private val until = initial.toMutableMap()
    val size: Int get() = slots.size

    private fun tag(index: Int, task: GeminiTask) = "${slots[index]}:${task.name}"
    private fun laneTag(index: Int, lane: String) = "${slots[index]}:$lane"

    /** Lane variants (a lane is any label, such as a model id) so other features share the same parking logic. */
    fun isLaneAvailable(index: Int, lane: String): Boolean = (until[laneTag(index, lane)] ?: 0L) <= wallClock()

    fun parkLane(index: Int, lane: String, untilMs: Long) {
        until[laneTag(index, lane)] = untilMs
        val now = wallClock()
        until.entries.removeAll { it.value <= now }
        persist(until.toMap())
    }

    /** Milliseconds until the soonest parked lane of any key is usable again (null if none is parked). */
    fun soonestLaneRetryMs(lanes: List<String>): Long? {
        val now = wallClock()
        return slots.indices.flatMap { i -> lanes.mapNotNull { until[laneTag(i, it)]?.minus(now)?.takeIf { ms -> ms > 0 } } }.minOrNull()
    }

    fun isAvailable(index: Int, task: GeminiTask): Boolean = (until[tag(index, task)] ?: 0L) <= wallClock()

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

    fun park(index: Int, task: GeminiTask, untilMs: Long) {
        until[tag(index, task)] = untilMs
        val now = wallClock()
        until.entries.removeAll { it.value <= now }
        persist(until.toMap())
    }

    /** Milliseconds until the soonest parked key is usable again for this task (null if none is parked). */
    fun soonestRetryMs(task: GeminiTask): Long? {
        val now = wallClock()
        return slots.indices.mapNotNull { until[tag(it, task)]?.minus(now)?.takeIf { ms -> ms > 0 } }.minOrNull()
    }
}
