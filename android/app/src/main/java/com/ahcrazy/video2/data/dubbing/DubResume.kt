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
import com.ahcrazy.video2.core.dubbing.GeminiTrait
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.geminiPresets
import com.ahcrazy.video2.core.dubbing.take
import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import java.io.File
import java.security.MessageDigest

private const val KEEP_MS = 3L * 24 * 60 * 60 * 1000
/** Saved dubbing now lives in the app's private files (Android never clears it to free space), so it can be kept much longer. */
private const val KEEP_PERSISTENT_MS = 30L * 24 * 60 * 60 * 1000
private const val STORE_MAX_BYTES = 3L * 1024 * 1024 * 1024
private const val STORE_PRUNE_EVERY_MS = 10L * 60 * 1000
private const val MAX_TAKE_FILE = 8L * 1024 * 1024
/** Short lines ("آه", "لا", "تمام") are the ones that repeat across episodes, so only they are shared between videos. */
private const val SHARED_MAX_TEXT = 40
private const val SHARED_KEEP_MS = 60L * 24 * 60 * 60 * 1000
private const val SHARED_MAX_BYTES = 300L * 1024 * 1024

private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    .joinToString("") { "%02x".format(it) }.take(40)

/**
 * Checkpoint for one video's dub, kept in the app's private files: every finished voice line and the speaker analysis.
 * A restart (or a retry the next day) reuses them instead of spending quota again. It's only a cache,
 * the saved dub itself is still produced by the normal render. No keys or account data are stored here.
 */
internal class DubResume(private val dir: File, private val now: () -> Long = System::currentTimeMillis,
                         private val keepMs: Long = KEEP_MS, private val shared: File? = null) {
    init { prune() }

    private fun prune() {
        runCatching { dir.listFiles()?.forEach { if (now() - it.lastModified() > keepMs) it.delete() } }
    }

    /** Whether a finished line is saved, without reading its audio. */
    fun has(take: GeminiTake): Boolean = runCatching { ownTake(take) || adoptShared(take) }.getOrDefault(false)

    private fun ownTake(take: GeminiTake) = takeFile(take).let { it.isFile && it.length() in 46..MAX_TAKE_FILE }

    private fun sharedFile(take: GeminiTake): File? =
        shared?.takeIf { take.text.length <= SHARED_MAX_TEXT }?.let { File(it, takeFile(take).name) }

    /** A short line another episode already voiced (same voice, language, tone and words) is reused instead of asking again. */
    private fun adoptShared(take: GeminiTake): Boolean {
        val source = sharedFile(take)?.takeIf { it.isFile && it.length() in 46..MAX_TAKE_FILE } ?: return false
        return runCatching {
            dir.mkdirs()
            source.copyTo(takeFile(take), overwrite = true)
            source.setLastModified(now())
            true
        }.getOrDefault(false)
    }

    /**
     * Which speakers were moved to a backup voice (so all their lines use one engine) and which backup engine speaks each,
     * so a restart keeps every speaker on one voice. Speaker ids only, no keys.
     */
    fun saveSpeakerEngines(moved: Set<Int>, engines: Map<Int, String>) {
        runCatching {
            val json = JSONObject().put("v", 1).put("moved", JSONArray(moved.sorted()))
                .put("engines", JSONObject().also { o -> engines.forEach { (speaker, name) -> o.put(speaker.toString(), name) } })
            writeAtomically("engines.json", json.toString())
        }
    }

    fun loadSpeakerEngines(): Pair<Set<Int>, Map<Int, String>> = runCatching {
        val file = File(dir, "engines.json").takeIf { it.isFile && it.length() < 256 * 1024 } ?: return emptySet<Int>() to emptyMap()
        val json = JSONObject(file.readText())
        if (json.optInt("v") != 1) return emptySet<Int>() to emptyMap()
        val moved = json.optJSONArray("moved")?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }.orEmpty()
        val engines = json.optJSONObject("engines")?.let { o -> o.keys().asSequence().mapNotNull { k ->
            k.toIntOrNull()?.let { it to o.optString(k) }?.takeIf { it.second.isNotBlank() }
        }.toMap() }.orEmpty()
        moved to engines
    }.getOrDefault(emptySet<Int>() to emptyMap())

    private fun takeFile(take: GeminiTake) = File(dir, "take-" + sha("${take.voice}\u0000${take.language}\u0000${take.style}\u0000${take.text}") + ".wav")

    fun takeOrNull(take: GeminiTake): ByteArray? = runCatching {
        if (!ownTake(take)) adoptShared(take)
        takeFile(take).takeIf { it.isFile && it.length() in 46..MAX_TAKE_FILE }?.readBytes()
    }.getOrNull()

    fun save(take: GeminiTake, wav: ByteArray) {
        runCatching {
            dir.mkdirs()
            val target = takeFile(take)
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeBytes(wav)
            if (!tmp.renameTo(target)) tmp.delete()
            sharedFile(take)?.let { copy -> copy.parentFile?.mkdirs(); if (target.isFile) target.copyTo(copy, overwrite = true) }
        }
    }

    /** Removes one saved line, so a review can make it again. */
    fun delete(take: GeminiTake) { runCatching { takeFile(take).delete() } }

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
    fun recordPlan(plan: DubPlan, takeOf: (DubLine) -> GeminiTake?) {
        runCatching {
            val marks = plan.lines.mapNotNull { line ->
                takeOf(line)?.let { DubLineMark(line.number, takeFile(it).name, dubMsOf(line.start, line.end), takeFile(it.asBackupTake()).name) }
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
        @Volatile private var lastStorePrune = 0L
        fun forVideo(cacheDir: File, videoId: String) = DubResume(File(cacheDir, "kadr-dub-resume/" + sha(videoId)))

        /**
         * The dubbing checkpoint of a video, kept in the app's files folder (not the cache, which Android or the user can wipe
         * and which would throw away the day's Gemini quota). A checkpoint left in the old cache folder is moved over once.
         */
        fun forVideo(context: Context, videoId: String): DubResume {
            val app = context.applicationContext
            val name = "kadr-dub-resume/" + sha(videoId)
            val target = File(app.filesDir, name)
            val legacy = File(app.cacheDir, name)
            if (legacy.isDirectory && !target.exists()) runCatching {
                target.parentFile?.mkdirs()
                if (!legacy.renameTo(target)) { legacy.copyRecursively(target, overwrite = true); legacy.deleteRecursively() }
            }
            val shared = File(app.filesDir, "kadr-dub-shared")
            tidyInBackground(File(app.filesDir, "kadr-dub-resume"), shared, target)
            return DubResume(target, keepMs = KEEP_PERSISTENT_MS, shared = shared)
        }

        /**
         * Keeps both stores under their limits. This looks at every saved voice line of every video (thousands of files), and the dub
         * sheet opens a checkpoint on the main thread, so it runs on a thread of its own, at most once in ten minutes. [current], the
         * video that is being opened, is never the one dropped.
         */
        private fun tidyInBackground(store: File, shared: File, current: File) {
            val nowMs = System.currentTimeMillis()
            synchronized(stateLock) {
                if (nowMs - lastStorePrune < STORE_PRUNE_EVERY_MS) return
                lastStorePrune = nowMs
            }
            Thread({
                pruneStore(store, force = true, keep = current)
                pruneShared(shared)
            }, "dub-store-tidy").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
        }

        /** Shared short takes: dropped after 60 days unused, and the oldest go first above 300 MB. */
        internal fun pruneShared(dir: File, nowMs: Long = System.currentTimeMillis()) {
            runCatching {
                val files = dir.listFiles()?.filter { it.isFile }.orEmpty().sortedBy { it.lastModified() }.toMutableList()
                files.removeAll { f -> (nowMs - f.lastModified() > SHARED_KEEP_MS).also { if (it) f.delete() } }
                var total = files.sumOf { it.length() }
                for (f in files) { if (total <= SHARED_MAX_BYTES) break; total -= f.length(); f.delete() }
            }
        }

        /** Keeps the whole checkpoint store under a size limit by dropping the longest-untouched videos first. */
        internal fun pruneStore(root: File, maxBytes: Long = STORE_MAX_BYTES, nowMs: Long = System.currentTimeMillis(), force: Boolean = false,
                                keep: File? = null) {
            if (!force && nowMs - lastStorePrune < STORE_PRUNE_EVERY_MS) return
            lastStorePrune = nowMs
            runCatching {
                val dirs = root.listFiles { f -> f.isDirectory }?.map { d ->
                    val files = d.listFiles().orEmpty()
                    Triple(d, files.sumOf { it.length() }, files.maxOfOrNull { it.lastModified() } ?: 0L)
                }.orEmpty().sortedBy { it.third }
                var total = dirs.sumOf { it.second }
                for ((dir, size, _) in dirs) {
                    if (total <= maxBytes) break
                    if (dir == keep) continue
                    dir.deleteRecursively()
                    total -= size
                }
            }
        }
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
            .put("traits", JSONArray(notes.traits.map { (id, t) -> JSONObject().put("id", id).put("trait", t.name) }))
            .put("cues", JSONArray(notes.cues.map { (cue, p) ->
                JSONObject().put("cue", cue).put("tone", p.tone.name).put("reaction", p.reaction?.name ?: JSONObject.NULL).put("first", p.reactionFirst)
            })))

    fun loadScene(index: Int, start: Long, end: Long): GeminiNotes? = runCatching {
        val o = read(file("scene", index), start, end) ?: return null
        val v = o.getJSONArray("voices")
        val c = o.getJSONArray("cues")
        val tr = o.optJSONArray("traits")
        GeminiNotes(
            (0 until v.length()).associate { i -> v.getJSONObject(i).let { it.getInt("id") to GeminiRegister.valueOf(it.getString("register")) } },
            (0 until c.length()).associate { i -> c.getJSONObject(i).let {
                it.getInt("cue") to GeminiPerformance(GeminiTone.valueOf(it.getString("tone")),
                    if (it.isNull("reaction")) null else GeminiReaction.valueOf(it.getString("reaction")), it.optBoolean("first"))
            } },
            if (tr == null) emptyMap() else (0 until tr.length()).mapNotNull { i -> tr.getJSONObject(i).let { t ->
                runCatching { t.getInt("id") to GeminiTrait.valueOf(t.getString("trait")) }.getOrNull() } }.toMap())
    }.getOrNull()
}
