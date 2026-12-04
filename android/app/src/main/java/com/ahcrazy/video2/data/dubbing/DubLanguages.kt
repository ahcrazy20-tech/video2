package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.model.DubbedInfo
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.LibraryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Finished dubs of one video in several languages. The player and the exporter keep using the single "active" dub of the video;
 * every language is also kept here as its own file, and [activate] makes one of them the active dub again.
 */
internal object DubLanguages {
    class Saved(val code: String, val wav: File, val info: DubbedInfo)

    private fun dir(library: LibraryStore, videoId: String) = File(File(library.dubsDir, videoId), "langs").apply { mkdirs() }
    private fun safe(code: String) = code.filter { it.isLetterOrDigit() || it == '-' }.ifBlank { "x" }

    /** Keeps a copy of the video's current dub under [code]. */
    suspend fun keep(library: LibraryStore, video: SavedVideo, code: String): Boolean = withContext(Dispatchers.IO) {
        val current = library.byId(video.id) ?: return@withContext false
        val wav = current.dubbedAudioPath?.let(::File)?.takeIf { it.isFile } ?: return@withContext false
        val info = current.dubbedInfo ?: return@withContext false
        val dir = dir(library, video.id)
        val target = File(dir, "${safe(code)}.wav")
        wav.copyTo(target, overwrite = true)
        File(dir, "${safe(code)}.json").writeText(toJson(info).toString())
        true
    }

    suspend fun list(library: LibraryStore, videoId: String): List<Saved> = withContext(Dispatchers.IO) {
        val dir = File(File(library.dubsDir, videoId), "langs")
        dir.listFiles { f -> f.extension == "wav" }.orEmpty().sortedBy { it.name }.mapNotNull { wav ->
            val info = runCatching { fromJson(JSONObject(File(dir, wav.nameWithoutExtension + ".json").readText())) }.getOrNull()
            info?.let { Saved(wav.nameWithoutExtension, wav, it) }
        }
    }

    /** Makes the saved dub of [code] the one the player and the exporter use. */
    suspend fun activate(library: LibraryStore, video: SavedVideo, code: String): Boolean = withContext(Dispatchers.IO) {
        val saved = list(library, video.id).firstOrNull { it.code == code } ?: return@withContext false
        val current = library.byId(video.id) ?: return@withContext false
        val dir = File(library.dubsDir, video.id).apply { mkdirs() }
        val copy = File(dir, "dub-${UUID.randomUUID()}.wav")
        saved.wav.copyTo(copy)
        val old = library.attachDub(current, copy, saved.info.copy(createdAt = System.currentTimeMillis()))
        if (old == null) { copy.delete(); return@withContext false }
        old.dubbedAudioPath?.let { p -> runCatching { File(p).takeIf { it.canonicalFile.parentFile == dir.canonicalFile && it != copy }?.delete() } }
        true
    }

    internal fun toJson(d: DubbedInfo) = JSONObject().put("provider", d.provider).put("voice", d.voice).put("language", d.language)
        .put("createdAt", d.createdAt).put("totalDuration", d.totalDuration).put("partial", d.partial)
        .put("spokenMs", JSONArray(d.spokenMs))

    internal fun fromJson(o: JSONObject) = DubbedInfo(o.getString("provider"), o.getString("voice"), o.getString("language"),
        o.optLong("createdAt"), o.optDouble("totalDuration"), o.optBoolean("partial"),
        o.optJSONArray("spokenMs")?.let { a -> (0 until a.length()).map { a.getLong(it) } } ?: emptyList())
}
