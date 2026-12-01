package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.GeminiCharacter
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiMatch
import com.ahcrazy.video2.core.dubbing.GeminiPerformance
import com.ahcrazy.video2.core.dubbing.GeminiReaction
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiSpeechWord
import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.geminiPresets
import com.ahcrazy.video2.core.dubbing.take
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

private const val KEEP_MS = 3L * 24 * 60 * 60 * 1000
private const val MAX_TAKE_FILE = 8L * 1024 * 1024

private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    .joinToString("") { "%02x".format(it) }.take(40)

/**
 * Checkpoint for one video's dub, kept in the app cache: every finished voice line and the speaker analysis.
 * A restart (or a retry the next day) reuses them instead of spending quota again. It's only a cache,
 * the saved dub itself is still produced by the normal render. No keys or account data are stored here.
 */
internal class DubResume(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    init { prune() }

    private fun prune() {
        runCatching { dir.listFiles()?.forEach { if (now() - it.lastModified() > KEEP_MS) it.delete() } }
    }

    private fun takeFile(take: GeminiTake) = File(dir, "take-" + sha("${take.voice}\u0000${take.language}\u0000${take.style}\u0000${take.text}") + ".wav")

    fun takeOrNull(take: GeminiTake): ByteArray? = runCatching {
        takeFile(take).takeIf { it.isFile && it.length() in 46..MAX_TAKE_FILE }?.readBytes()
    }.getOrNull()

    fun save(take: GeminiTake, wav: ByteArray) {
        runCatching {
            dir.mkdirs()
            val target = takeFile(take)
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeBytes(wav)
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }

    fun saveDirection(signature: String, direction: GeminiDirection) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "direction.json.tmp")
            tmp.writeText(directionToJson(signature, direction).toString())
            if (!tmp.renameTo(File(dir, "direction.json"))) tmp.delete()
        }
    }

    fun loadDirection(signature: String, plan: DubPlan): GeminiDirection? = runCatching {
        val file = File(dir, "direction.json").takeIf { it.isFile && it.length() < 4L * 1024 * 1024 } ?: return null
        directionFromJson(JSONObject(file.readText()), signature, plan)
    }.getOrNull()

    fun clear() { runCatching { dir.deleteRecursively() } }

    // --- Progress record for the dubbing control screen (plan.json = which lines, state.json = what the render is doing) ---

    /** Remember which lines this render needs and where each one's audio is kept, so progress can be counted without a run. */
    fun recordPlan(plan: DubPlan, direction: GeminiDirection, options: GeminiOptions) {
        runCatching {
            val marks = plan.lines.mapNotNull { line ->
                direction.take(line, options)?.let { DubLineMark(line.number, takeFile(it).name, dubMsOf(line.start, line.end)) }
            }
            writeAtomically("plan.json", dubMarksToJson(marks).toString())
        }
    }

    fun recordState(state: DubRunState, issue: String? = null, retryAtMs: Long = 0L, skipped: List<Int>? = null) {
        runCatching {
            synchronized(stateLock) {
                val keep = if (skipped != null) emptyList() else runCatching {
                    File(dir, "state.json").takeIf { it.isFile }?.let { dubProgressFromJson(emptyList(), JSONObject(it.readText())).skipped }
                }.getOrNull().orEmpty()
                writeAtomically("state.json", dubStateToJson(state, issue, retryAtMs, skipped, now(), keep).toString())
            }
        }
    }

    fun readProgress(): DubProgressRecord? = runCatching {
        val plan = File(dir, "plan.json").takeIf { it.isFile && it.length() < 8L * 1024 * 1024 }
        val state = File(dir, "state.json").takeIf { it.isFile && it.length() < 1024 * 1024 }
        if (plan == null && state == null) return null
        dubProgressFromJson(plan?.let { dubMarksFromJson(JSONObject(it.readText())) }.orEmpty(), state?.let { JSONObject(it.readText()) })
    }.getOrNull()

    /** Folder that holds the saved voice lines, for existence checks. */
    val folder: File get() = dir

    private fun writeAtomically(name: String, text: String) {
        dir.mkdirs()
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(File(dir, name))) tmp.delete()
    }

    /** Finished speaker parts and tone scenes of the analysis for this exact source (see [AnalysisCheckpoint]). */
    fun analysis(signature: String) = AnalysisCheckpoint(dir, signature)

    /** How many analysis steps (speaker parts + scenes) are saved, to offer a Resume button. */
    fun analysisSteps(): Int = runCatching {
        dir.listFiles()?.count { it.name.startsWith("part-") || it.name.startsWith("scene-") } ?: 0
    }.getOrDefault(0)

    companion object {
        private val stateLock = Any()
        fun forVideo(cacheDir: File, videoId: String) = DubResume(File(cacheDir, "kadr-dub-resume/" + sha(videoId)))
        fun signature(vararg parts: Any?): String = sha(parts.joinToString("|"))
    }
}

internal fun directionToJson(signature: String, d: GeminiDirection): JSONObject = JSONObject()
    .put("v", 1).put("sig", signature)
    .put("cast", JSONArray(d.cast.map { c ->
        JSONObject().put("id", c.id).put("register", c.register.name).put("voice", c.preset.name)
            .put("overridden", c.overridden).put("unlinked", c.unlinked)
    })).put("skippedScenes", d.skippedScenes)
    .put("matches", JSONArray(d.matches.map { (cue, m) ->
        JSONObject().put("cue", cue).put("speaker", m.speaker).put("uncertain", m.uncertain).put("estimated", m.estimated)
    }))
    .put("performance", JSONArray(d.performance.map { (cue, p) ->
        JSONObject().put("cue", cue).put("tone", p.tone.name).put("reaction", p.reaction?.name ?: JSONObject.NULL)
            .put("first", p.reactionFirst)
    }))

/** Returns null unless it matches this exact source and covers every cue with a known speaker. */
internal fun directionFromJson(json: JSONObject, signature: String, plan: DubPlan): GeminiDirection? {
    if (json.optInt("v") != 1 || json.optString("sig") != signature) return null
    val cast = json.getJSONArray("cast").let { a -> (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        GeminiCharacter(o.getInt("id"), GeminiRegister.valueOf(o.getString("register")),
            geminiPresets.first { it.name == o.getString("voice") }, o.optBoolean("overridden"), o.optBoolean("unlinked"))
    } }
    val matches = json.getJSONArray("matches").let { a -> (0 until a.length()).associate { i ->
        val o = a.getJSONObject(i)
        o.getInt("cue") to GeminiMatch(o.getInt("speaker"), o.optBoolean("uncertain"), o.optBoolean("estimated"))
    } }
    val performance = json.getJSONArray("performance").let { a -> (0 until a.length()).associate { i ->
        val o = a.getJSONObject(i)
        o.getInt("cue") to GeminiPerformance(GeminiTone.valueOf(o.getString("tone")),
            if (o.isNull("reaction")) null else GeminiReaction.valueOf(o.getString("reaction")), o.optBoolean("first"))
    } }
    val speakers = cast.map { it.id }.toSet()
    if (cast.isEmpty() || plan.lines.any { line -> matches[line.number]?.speaker.let { it == null || it !in speakers } }) return null
    return GeminiDirection(cast, matches, performance, json.optInt("skippedScenes"))
}

/**
 * Per-step results of one analysis (speaker part N, tone scene N), saved as each step finishes so a failure
 * or a restart continues from the first unfinished step. Entries only count for the same source signature,
 * the same time range and the same cues.
 */
internal class AnalysisCheckpoint(private val dir: File, private val signature: String) {
    private fun file(kind: String, index: Int) = File(dir, "$kind-${signature.take(12)}-$index.json")
    private fun write(f: File, json: JSONObject) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(f)) tmp.delete()
        }
    }
    private fun read(f: File, start: Long, end: Long): JSONObject? = runCatching {
        f.takeIf { it.isFile && it.length() < 2L * 1024 * 1024 }?.let { JSONObject(it.readText()) }
            ?.takeIf { it.optString("sig") == signature && it.optLong("start") == start && it.optLong("end") == end }
    }.getOrNull()

    fun savePart(index: Int, start: Long, end: Long, words: List<GeminiSpeechWord>, estimated: Boolean) = write(file("part", index),
        JSONObject().put("sig", signature).put("start", start).put("end", end).put("estimated", estimated)
            .put("words", JSONArray(words.map { JSONArray(listOf<Any>(it.label, it.start, it.end)) })))

    fun loadPart(index: Int, start: Long, end: Long): GeminiSpeakerResult? = runCatching {
        val o = read(file("part", index), start, end) ?: return null
        val a = o.getJSONArray("words")
        GeminiSpeakerResult((0 until a.length()).map { i -> a.getJSONArray(i).let { GeminiSpeechWord(it.getString(0), it.getLong(1), it.getLong(2)) } },
            o.getBoolean("estimated"))
    }.getOrNull()

    fun saveScene(index: Int, start: Long, end: Long, notes: GeminiNotes) = write(file("scene", index),
        JSONObject().put("sig", signature).put("start", start).put("end", end)
            .put("voices", JSONArray(notes.voices.map { (id, r) -> JSONObject().put("id", id).put("register", r.name) }))
            .put("cues", JSONArray(notes.cues.map { (cue, p) ->
                JSONObject().put("cue", cue).put("tone", p.tone.name).put("reaction", p.reaction?.name ?: JSONObject.NULL).put("first", p.reactionFirst)
            })))

    fun loadScene(index: Int, start: Long, end: Long): GeminiNotes? = runCatching {
        val o = read(file("scene", index), start, end) ?: return null
        val v = o.getJSONArray("voices")
        val c = o.getJSONArray("cues")
        GeminiNotes(
            (0 until v.length()).associate { i -> v.getJSONObject(i).let { it.getInt("id") to GeminiRegister.valueOf(it.getString("register")) } },
            (0 until c.length()).associate { i -> c.getJSONObject(i).let {
                it.getInt("cue") to GeminiPerformance(GeminiTone.valueOf(it.getString("tone")),
                    if (it.isNull("reaction")) null else GeminiReaction.valueOf(it.getString("reaction")), it.optBoolean("first"))
            } })
    }.getOrNull()
}
