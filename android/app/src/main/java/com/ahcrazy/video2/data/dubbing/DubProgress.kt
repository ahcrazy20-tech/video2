package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.model.SavedVideo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the last render of a video was doing, written by the dubbing sheet next to the saved voice lines. */
internal enum class DubRunState { RUNNING, WAITING, PAUSED, FAILED, DONE }

/** One planned voice line: the checkpoint file that holds its audio once generated, and how long the cue is. */
internal data class DubLineMark(val number: Int, val file: String, val ms: Long, /** The same take spoken by a backup voice (a moved speaker): either file counts as done. */ val alt: String = "")

/** The persisted picture of one video's dub: its planned lines plus the last known state. */
internal data class DubProgressRecord(
    val marks: List<DubLineMark> = emptyList(), val state: DubRunState? = null, val issue: String? = null,
    val retryAtMs: Long = 0L, val skipped: List<Int> = emptyList(), val updatedAt: Long = 0L,
)

internal fun dubMarksToJson(marks: List<DubLineMark>): JSONObject = JSONObject().put("v", 1).put("lines", JSONArray(marks.map {
    JSONArray().put(it.number).put(it.file).put(it.ms).put(it.alt)
}))

internal fun dubMarksFromJson(json: JSONObject): List<DubLineMark> {
    if (json.optInt("v") != 1) return emptyList()
    val lines = json.optJSONArray("lines") ?: return emptyList()
    return (0 until lines.length()).mapNotNull { i ->
        val a = lines.optJSONArray(i) ?: return@mapNotNull null
        val file = a.optString(1)
        // Only plain checkpoint file names, never a path.
        if (file.isEmpty() || '/' in file || '\\' in file || file.startsWith(".")) null else DubLineMark(a.optInt(0), file, a.optLong(2), a.optString(3).takeIf { alt -> alt.isNotEmpty() && '/' !in alt && '\\' !in alt && !alt.startsWith(".") }.orEmpty())
    }
}

internal fun dubStateToJson(state: DubRunState, issue: String?, retryAtMs: Long, skipped: List<Int>?, updatedAt: Long,
                            keepSkipped: List<Int>): JSONObject = JSONObject().put("v", 1).put("state", state.name)
    .put("issue", issue ?: JSONObject.NULL).put("retryAt", retryAtMs).put("updatedAt", updatedAt)
    .put("skipped", JSONArray(skipped ?: keepSkipped))

internal fun dubProgressFromJson(marks: List<DubLineMark>, state: JSONObject?): DubProgressRecord {
    if (state == null || state.optInt("v") != 1) return DubProgressRecord(marks)
    val skipped = state.optJSONArray("skipped")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty()
    return DubProgressRecord(marks, runCatching { DubRunState.valueOf(state.optString("state")) }.getOrNull(),
        if (state.isNull("issue")) null else state.optString("issue"), state.optLong("retryAt"), skipped, state.optLong("updatedAt"))
}

internal enum class DubStatus { NOT_STARTED, RUNNING, WAITING, PAUSED, FAILED, PARTIAL, COMPLETE }

/** A render that stopped writing updates this long ago, without a waiting countdown, was cut off (app closed or killed). */
internal const val DUB_STALE_MS = 5L * 60_000L

internal fun classifyDub(done: Int, state: DubRunState?, hasDub: Boolean, skipped: Int, retryAtMs: Long,
                         quotaResetMs: Long, updatedAt: Long, now: Long, total: Int = 0, partialDub: Boolean = false): DubStatus {
    val status = classifyDubState(done, state, hasDub, skipped, retryAtMs, quotaResetMs, updatedAt, now, total, partialDub)
    // "Complete" with planned lines still missing (and none skipped on purpose) is an unfinished dub: it must offer Continue.
    return if (status == DubStatus.COMPLETE && total > 0 && done < total && skipped == 0) DubStatus.PAUSED else status
}

private fun classifyDubState(done: Int, state: DubRunState?, hasDub: Boolean, skipped: Int, retryAtMs: Long,
                         quotaResetMs: Long, updatedAt: Long, now: Long, total: Int, partialDub: Boolean): DubStatus {
    val fresh = now - updatedAt <= DUB_STALE_MS
    // Every planned line is generated and a complete dub file exists, but the last state write never landed
    // (the render was cut off after saving). That is a finished dub, not a paused one.
    val finishedAnyway = hasDub && !partialDub && total > 0 && done >= total
    if (finishedAnyway && state != null && state != DubRunState.DONE &&
        !(state == DubRunState.RUNNING && fresh) && !(state == DubRunState.WAITING && retryAtMs > now))
        return if (skipped > 0) DubStatus.PARTIAL else DubStatus.COMPLETE
    return when (state) {
        DubRunState.RUNNING -> if (fresh) DubStatus.RUNNING else DubStatus.PAUSED
        DubRunState.WAITING -> if (retryAtMs > now) DubStatus.WAITING else if (fresh) DubStatus.RUNNING else DubStatus.PAUSED
        DubRunState.FAILED -> if (quotaResetMs > now) DubStatus.WAITING else DubStatus.FAILED
        DubRunState.PAUSED -> DubStatus.PAUSED
        DubRunState.DONE -> if (!hasDub) DubStatus.PAUSED else if (skipped > 0) DubStatus.PARTIAL else DubStatus.COMPLETE
        null -> if (hasDub) DubStatus.COMPLETE else if (done > 0) DubStatus.PAUSED else DubStatus.NOT_STARTED
    }
}

/** One row of the dubbing control screen. */
internal data class DubRow(
    val video: SavedVideo, val status: DubStatus, val doneLines: Int, val totalLines: Int,
    val doneSec: Double, val totalSec: Double, val skipped: Int, val issue: DubIssue?,
    /** When the current wait (per-minute limit or daily quota) ends, or 0. */
    val waitUntilMs: Long, val hasCheckpoint: Boolean, val provider: String?, val updatedAt: Long,
) {
    val percent: Int get() = if (totalLines <= 0) (if (status == DubStatus.COMPLETE || status == DubStatus.PARTIAL) 100 else 0)
        else (doneLines * 100L / totalLines).toInt().coerceIn(0, 100)
    val fraction: Float get() = percent / 100f
    val canContinue: Boolean get() = status != DubStatus.COMPLETE && status != DubStatus.RUNNING
}

internal fun buildDubRow(video: SavedVideo, record: DubProgressRecord?, exists: (String) -> Boolean,
                         quotaResetMs: Long, now: Long): DubRow {
    val marks = record?.marks.orEmpty()
    val finished = marks.filter { exists(it.file) || (it.alt.isNotEmpty() && exists(it.alt)) }
    val hasDub = video.hasDubbedAudio
    val skipped = record?.skipped?.size ?: 0
    val status = classifyDub(finished.size, record?.state, hasDub, skipped, record?.retryAtMs ?: 0L, quotaResetMs,
        record?.updatedAt ?: 0L, now, marks.size, video.dubbedInfo?.partial == true)
    val totalSec = if (marks.isNotEmpty()) marks.sumOf { it.ms } / 1000.0 else video.dubbedInfo?.totalDuration ?: 0.0
    val doneSec = if (marks.isNotEmpty()) finished.sumOf { it.ms } / 1000.0 else if (hasDub) totalSec else 0.0
    val issue = record?.issue?.let { name -> runCatching { DubIssue.valueOf(name) }.getOrNull() }
    val wait = when (status) {
        DubStatus.WAITING -> maxOf(record?.retryAtMs ?: 0L, if (record?.state == DubRunState.FAILED) quotaResetMs else 0L)
        else -> 0L
    }
    return DubRow(video, status, if (marks.isEmpty() && hasDub) 0 else finished.size, marks.size, doneSec, totalSec, skipped,
        issue.takeIf { status == DubStatus.FAILED || status == DubStatus.PAUSED || status == DubStatus.WAITING }, wait,
        marks.isNotEmpty(), video.dubbedInfo?.provider, record?.updatedAt ?: 0L)
}

/** When every saved Gemini key is parked for speech, the moment the first one is usable again; otherwise 0. */
internal fun quotaResetFor(parkedUntil: Map<String, Long>, slots: List<String>, now: Long): Long {
    if (slots.isEmpty()) return 0L
    val until = slots.map { parkedUntil["$it:SPEECH"] ?: 0L }
    return if (until.all { it > now }) (until.minOrNull() ?: 0L) else 0L
}

internal fun dubMsOf(startFrames: Long, endFrames: Long): Long = (endFrames - startFrames) * 1000L / DUB_SAMPLE_RATE

/** Rows for the control screen: videos with dubbing activity first (most recent first), then ones ready to dub. */
internal fun orderDubRows(rows: List<DubRow>): List<DubRow> =
    rows.sortedWith(compareBy<DubRow>({ it.status == DubStatus.NOT_STARTED }, { -it.updatedAt }, { -it.video.createdAt }))

internal fun dubCheckpointExists(dir: File): (String) -> Boolean = { name -> File(dir, name).isFile }
