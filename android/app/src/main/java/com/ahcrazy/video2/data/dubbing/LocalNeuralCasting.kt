package com.ahcrazy.video2.data.dubbing

import android.content.Context
import android.util.AtomicFile
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.LocalCastOrigin
import com.ahcrazy.video2.core.dubbing.LocalNeuralCast
import com.ahcrazy.video2.core.dubbing.LocalNeuralSpeaker
import com.ahcrazy.video2.core.dubbing.storedDirection
import com.ahcrazy.video2.data.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Local speaker analysis and per-video voice choices. Never constructs a Gemini client or uploads media or text. */
internal object LocalNeuralCasting {
    private fun file(filesDir: File, videoId: String) =
        File(File(filesDir, "local-neural-casts"), "${videoId.filter { it.isLetterOrDigit() || it == '-' }}.json")

    private fun signature(source: DubSource, media: GeminiDubMedia) =
        DubResume.signature(source.file.absolutePath, source.length, source.modified, media.signature)

    private fun savedNotes(source: DubSource) = storedDirection(source.plan,
        StoredAnalysisFile.read(StoredAnalysisFile.forSubtitle(source.file)).filterNot { it.fromText })

    /** Text-only guesses are not evidence of a particular voice. */
    fun hasAudioNotes(source: DubSource): Boolean = StoredAnalysisFile.read(StoredAnalysisFile.forSubtitle(source.file))
        .count { !it.fromText } * 10 >= source.plan.lines.size * 9

    fun load(context: Context, videoId: String, source: DubSource, media: GeminiDubMedia): LocalNeuralCast? = runCatching {
        val path = file(context.filesDir, videoId)
        if (!path.isFile) return null
        val root = JSONObject(AtomicFile(path).readFully().toString(Charsets.UTF_8))
        if (root.optString("signature") != signature(source, media)) return null
        decode(root).takeIf { it.covers(source.plan) && it.matches.keys == source.plan.lines.map { line -> line.number }.toSet() }
    }.getOrNull()

    @Synchronized fun save(context: Context, videoId: String, source: DubSource, media: GeminiDubMedia, cast: LocalNeuralCast) {
        require(cast.covers(source.plan))
        if (!source.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED)
        media.check()
        val path = file(context.filesDir, videoId).apply { parentFile?.mkdirs() }
        val atomic = AtomicFile(path)
        val output = atomic.startWrite()
        try {
            output.write(encode(cast).put("signature", signature(source, media)).toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (e: Exception) { atomic.failWrite(output); throw e }
    }

    fun clear(filesDir: File, videoId: String) { AtomicFile(file(filesDir, videoId)).delete() }

    /** In a fresh analysis, prefer saved audio-based annotations, otherwise run WeSpeaker completely on device.
     * Explicit re-analysis replaces only this local cast; it never overwrites the shared subtitle annotations.
     */
    suspend fun analyze(context: Context, videoId: String, source: DubSource, media: GeminiDubMedia,
                        force: Boolean = false, progress: suspend (Int, Int) -> Unit = { _, _ -> }): LocalNeuralCast =
        withContext(Dispatchers.IO) {
            if (!source.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED)
            media.check()
            if (!force) load(context, videoId, source, media)?.let { return@withContext it }
            val reused = if (force) null else savedNotes(source)
            val cast = if (reused != null) LocalNeuralCast.fromDirection(reused, LocalCastOrigin.SAVED_AUDIO_NOTES) else {
                if (!SpeakerModel.isReady(context)) throw DubFailure(DubIssue.NEEDS_DOWNLOAD)
                val notes = File.createTempFile("kadr-local-cast-", ".json", context.cacheDir)
                try {
                    var inferred = emptySet<Int>()
                    val ok = SpeakerDiarizer.ensureNotes(context, source, media, notes = notes, progress = progress, onUncertain = { inferred = it })
                    val direction = if (ok) storedDirection(source.plan, StoredAnalysisFile.read(notes)) else null
                    if (direction == null) throw DubFailure(if (VoiceProcessHealth.crashed) DubIssue.OFFLINE_CRASH else DubIssue.OFFLINE_SETUP)
                    LocalNeuralCast.fromDirection(direction, LocalCastOrigin.DEVICE).let { it.copy(uncertain = it.uncertain + inferred.intersect(it.matches.keys)) }
                } finally { AtomicFile(notes).delete() }
            }
            save(context, videoId, source, media, cast)
            DiagLog.log("dub", "local neural cast: ${cast.speakers.size} speakers, ${cast.matches.size} cues (${cast.origin})")
            cast
        }

    internal fun encode(cast: LocalNeuralCast): JSONObject = JSONObject()
        .put("origin", cast.origin.name)
        .put("speakers", JSONArray().apply {
            cast.speakers.forEach { put(JSONObject().put("id", it.id).put("register", it.register.name)
                .put("voice", it.voiceId).put("manual", it.overridden)) }
        })
        .put("matches", JSONArray().apply {
            cast.matches.toSortedMap().forEach { (cue, speaker) -> put(JSONArray().put(cue).put(speaker).put(cue in cast.uncertain)) }
        })

    internal fun decode(root: JSONObject): LocalNeuralCast {
        val cast = root.getJSONArray("speakers")
        val speakers = (0 until cast.length()).map { i ->
            val item = cast.getJSONObject(i)
            LocalNeuralSpeaker(item.getInt("id"), GeminiRegister.valueOf(item.getString("register")),
                item.getString("voice"), item.optBoolean("manual"))
        }
        val raw = root.getJSONArray("matches")
        val matches = linkedMapOf<Int, Int>()
        val uncertain = mutableSetOf<Int>()
        for (i in 0 until raw.length()) {
            val item = raw.getJSONArray(i)
            val cue = item.getInt(0)
            matches[cue] = item.getInt(1)
            if (item.optBoolean(2)) uncertain += cue
        }
        return LocalNeuralCast(speakers, matches, uncertain, LocalCastOrigin.valueOf(root.getString("origin")))
    }
}
