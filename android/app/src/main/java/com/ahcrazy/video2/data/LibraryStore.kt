package com.ahcrazy.video2.data

import android.content.Context
import android.util.AtomicFile
import com.ahcrazy.video2.core.model.DubbedInfo
import com.ahcrazy.video2.core.model.LibraryFolder
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** JSON-index library store in app-private storage — same idea as iOS LibraryStore. */
class LibraryStore(ctx: Context) {
    val videosDir: File = File(ctx.filesDir, "Videos").apply { mkdirs() }
    val thumbsDir: File = File(ctx.filesDir, "Thumbs").apply { mkdirs() }
    val subtitlesDir: File = File(ctx.filesDir, "Subtitles").apply { mkdirs() }
    val dubsDir: File = File(ctx.filesDir, "Dubbing").apply { mkdirs() }
    private val indexFile = AtomicFile(File(ctx.filesDir, "library.json"))
    private val filesRoot: File = ctx.filesDir
    private val cacheRoot: File = ctx.cacheDir

    private val _videos = MutableStateFlow<List<SavedVideo>>(emptyList())
    val videos: StateFlow<List<SavedVideo>> = _videos
    private val _folders = MutableStateFlow<List<LibraryFolder>>(emptyList())
    val folders: StateFlow<List<LibraryFolder>> = _folders

    private var damagedIndex: String? = null

    init { load() }

    @Synchronized fun load() {
        val raw = try {
            indexFile.openRead().bufferedReader().use { it.readText() }
        } catch (_: IOException) { return }
        val root = try { JSONObject(raw) } catch (_: org.json.JSONException) {
            damagedIndex = raw
            return
        }
        val va = root.optJSONArray("videos") ?: JSONArray()
        val videos = (0 until va.length()).mapNotNull { i ->
            runCatching { videoFromJson(va.getJSONObject(i)) }.getOrNull()
        }.sortedByDescending { it.createdAt }
        val fa = root.optJSONArray("folders") ?: JSONArray()
        val folders = (0 until fa.length()).mapNotNull { i ->
            runCatching {
                val o = fa.getJSONObject(i)
                LibraryFolder(o.getString("id"), o.getString("name"), o.optLong("createdAt"))
            }.getOrNull()
        }
        damagedIndex = raw.takeIf { videos.size != va.length() || folders.size != fa.length() ||
            root.optJSONArray("videos") == null || (root.has("folders") && root.optJSONArray("folders") == null) }
        _videos.value = videos
        _folders.value = folders
    }

    // Call only while holding the store lock; publish the new state after the complete index is written.
    private fun commit(videos: List<SavedVideo>, folders: List<LibraryFolder> = _folders.value, verifyWrite: Boolean = false) {
        // Preserve the original before the first write after a partial recovery.
        damagedIndex?.let { raw ->
            File.createTempFile("library-recovery-", ".json", filesRoot).writeText(raw)
            damagedIndex = null
        }
        val root = JSONObject()
        root.put("videos", JSONArray().apply { videos.forEach { put(videoToJson(it)) } })
        root.put("folders", JSONArray().apply {
            folders.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("createdAt", it.createdAt)) }
        })
        val data = root.toString().toByteArray(Charsets.UTF_8)
        val out = indexFile.startWrite()
        try {
            out.write(data)
            if (verifyWrite) out.fd.sync()
            indexFile.finishWrite(out)
        } catch (e: Exception) {
            indexFile.failWrite(out)
            throw e
        }
        // AtomicFile can log a failed final rename instead of throwing. Don't retire the old dub in that case.
        if (verifyWrite && !indexFile.openRead().use { it.readBytes().contentEquals(data) }) {
            throw IOException("Unable to commit the library index")
        }
        _videos.value = videos
        _folders.value = folders
    }

    @Synchronized internal fun archiveSnapshot() = _videos.value to _folders.value

    @Synchronized internal fun addRestored(restored: List<Pair<SavedVideo, String?>>) {
        val current = _videos.value
        val existing = current.mapTo(mutableSetOf()) { it.id }
        val folders = _folders.value.toMutableList()
        val additions = restored.map { (video, folderName) ->
            require(existing.add(video.id))
            val folder = folderName?.let { name ->
                folders.firstOrNull { it.name == name } ?: LibraryFolder(name = name).also(folders::add)
            }
            video.copy(folderId = folder?.id)
        }
        commit((additions + current).sortedByDescending { it.createdAt }, folders, verifyWrite = true)
    }

    internal fun isRestoredItem(video: SavedVideo): Boolean {
        if (video.extractionMethod != "library-restore") return false
        val item = File(video.localPath).parentFile ?: return false
        val pack = item.parentFile ?: return false
        return item.name == video.id && pack.parentFile == videosDir && RESTORED_DIRECTORY.matches(pack.name)
    }

    @Synchronized fun add(video: SavedVideo) = commit(listOf(video) + _videos.value.filterNot { it.id == video.id })
    @Synchronized fun update(video: SavedVideo) = commit(_videos.value.map { if (it.id == video.id) video else it })
    fun byId(id: String): SavedVideo? = _videos.value.firstOrNull { it.id == id }

    @Synchronized fun delete(item: SavedVideo) {
        val video = byId(item.id) ?: return
        commit(_videos.value.filter { it.id != video.id })
        val f = File(video.localPath)
        val parent = f.parentFile
        // A playlist imported as a regular file lives directly in Videos, not a download's bundle.
        if (parent != null && isRestoredItem(video)) {
            parent.deleteRecursively()
            parent.parentFile?.delete() // Only remove the containing pack if now empty.
        } else if (video.kind == MediaKind.HLS && f.name == "index.m3u8" && parent != null && parent.parentFile == videosDir && parent.name == video.id) {
            parent.deleteRecursively()
        } else f.delete()
        video.thumbnailPath?.let { File(it).delete() }
        video.subtitleFiles.values.forEach { File(it).delete() }
        video.subtitleTracks.values.forEach { File(it).delete() }
        File(subtitlesDir, video.id).deleteRecursively()
        video.dubbedAudioPath?.let { File(it).delete() }
        File(dubsDir, "${video.id}.music.wav").delete()
        File(dubsDir, video.id).takeIf { it.canonicalFile.parentFile == dubsDir.canonicalFile }?.deleteRecursively()
        // The saved voices, wording and notes of its dub (they were left behind: hundreds of MB per dubbed video).
        com.ahcrazy.video2.data.dubbing.DubLeftovers.clear(filesRoot, cacheRoot, video.id)
    }

    @Synchronized fun rename(video: SavedVideo, newTitle: String) {
        byId(video.id)?.let { update(it.copy(title = newTitle)) }
    }
    @Synchronized fun setFolder(video: SavedVideo, folderId: String?) {
        byId(video.id)?.let { update(it.copy(folderId = folderId)) }
    }
    @Synchronized fun updatePosition(video: SavedVideo, posSec: Double, durationSec: Double?) {
        byId(video.id)?.let {
            update(it.copy(lastPositionSec = posSec, durationSec = durationSec ?: it.durationSec,
                lastPlayedAt = System.currentTimeMillis()))
        }
    }
    /**
     * Remembers where a video stopped without writing the library file on the calling thread (the player calls this on the main thread
     * while it closes, and the whole index is rewritten for it). The new position is visible at once; the file is written a moment later
     * on a thread of its own, or by the next ordinary change, which writes everything.
     */
    @Synchronized fun savePositionSoon(video: SavedVideo, posSec: Double, durationSec: Double?) {
        val now = System.currentTimeMillis()
        if (_videos.value.none { it.id == video.id }) return
        _videos.value = _videos.value.map {
            if (it.id != video.id) it else it.copy(lastPositionSec = posSec, durationSec = durationSec ?: it.durationSec, lastPlayedAt = now)
        }
        dirty = true
        pendingWrite?.cancel(false)
        pendingWrite = writer.schedule({ flush() }, 400, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** Writes the index now if [savePositionSoon] left something unwritten (the app is going to the background). */
    @Synchronized fun flush() {
        if (!dirty) return
        dirty = false
        pendingWrite = null
        runCatching { commit(_videos.value) }.onFailure { dirty = true }
    }

    private var dirty = false
    private var pendingWrite: java.util.concurrent.ScheduledFuture<*>? = null
    private val writer by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "library-writer").apply { isDaemon = true } }
    }

    /** Replaces a video's saved page tracks and which of them dubbing uses ("orig" / "target"). */
    @Synchronized internal fun setSubtitleTracks(id: String, tracks: Map<String, String>, files: Map<String, String>, target: String?): Boolean {
        val video = byId(id) ?: return false
        update(video.copy(subtitleTracks = tracks, subtitleFiles = files, subtitleTargetLang = target))
        return true
    }

    @Synchronized internal fun attachSubtitles(id: String, path: String, files: Map<String, String>, target: String): Boolean {
        val video = byId(id)?.takeIf { it.localPath == path } ?: return false
        update(video.copy(subtitleFiles = files, subtitleTargetLang = target))
        return true
    }
    /** Attach a finished track without replacing the current video's position, folder or captions. */
    @Synchronized internal fun attachDub(source: SavedVideo, track: File, info: DubbedInfo): SavedVideo? {
        val current = byId(source.id)?.takeIf { it.localPath == source.localPath && it.subtitleFiles == source.subtitleFiles &&
            it.subtitleTargetLang == source.subtitleTargetLang } ?: return null
        if (!track.isFile) return null
        // A half-built track never replaces a finished dub.
        if (info.partial && current.dubbedInfo?.partial != true && current.hasDubbedAudio) return null
        val updated = current.copy(dubbedAudioPath = track.absolutePath, dubbedInfo = info)
        commit(_videos.value.map { if (it.id == current.id) updated else it }, verifyWrite = true)
        return current
    }

    /** Remove only the dubbed audio of a video; the video, captions and everything else stay as they are. */
    @Synchronized internal fun removeDub(id: String) {
        val video = byId(id) ?: return
        val path = video.dubbedAudioPath ?: return
        commit(_videos.value.map { if (it.id == id) it.copy(dubbedAudioPath = null, dubbedInfo = null) else it }, verifyWrite = true)
        runCatching { File(path).delete() }
    }

    @Synchronized fun createFolder(name: String) = commit(_videos.value, _folders.value + LibraryFolder(name = name))
    @Synchronized fun deleteFolder(folder: LibraryFolder) {
        commit(_videos.value.map { if (it.folderId == folder.id) it.copy(folderId = null) else it },
            _folders.value.filter { it.id != folder.id })
    }

    private fun videoToJson(v: SavedVideo) = JSONObject().apply {
        put("id", v.id); put("title", v.title); put("sourceUrl", v.sourceUrl)
        put("pageUrl", v.pageUrl ?: JSONObject.NULL); put("localPath", v.localPath)
        put("thumbnailPath", v.thumbnailPath ?: JSONObject.NULL); put("kind", v.kind.name)
        put("createdAt", v.createdAt); put("durationSec", v.durationSec ?: JSONObject.NULL)
        put("fileSize", v.fileSize); put("lastPositionSec", v.lastPositionSec); put("lastPlayedAt", v.lastPlayedAt)
        put("extractionMethod", v.extractionMethod); put("folderId", v.folderId ?: JSONObject.NULL)
        put("subtitleFiles", JSONObject(v.subtitleFiles as Map<*, *>))
        put("subtitleTargetLang", v.subtitleTargetLang ?: JSONObject.NULL)
        put("subtitleTracks", JSONObject(v.subtitleTracks as Map<*, *>))
        put("dubbedAudioPath", v.dubbedAudioPath ?: JSONObject.NULL)
        v.dubbedInfo?.let { d ->
            put("dubbedInfo", JSONObject().put("provider", d.provider).put("voice", d.voice).put("language", d.language)
                .put("createdAt", d.createdAt).put("totalDuration", d.totalDuration)
                .put("partial", d.partial).put("spokenMs", org.json.JSONArray(d.spokenMs)))
        }
    }

    private fun videoFromJson(o: JSONObject) = SavedVideo(
        id = o.getString("id"), title = o.getString("title"), sourceUrl = o.getString("sourceUrl"),
        pageUrl = o.optStringOrNull("pageUrl"), localPath = o.getString("localPath"),
        thumbnailPath = o.optStringOrNull("thumbnailPath"),
        kind = runCatching { MediaKind.valueOf(o.getString("kind")) }.getOrDefault(MediaKind.OTHER),
        createdAt = o.optLong("createdAt"), durationSec = if (o.isNull("durationSec")) null else o.optDouble("durationSec").takeIf { it.isFinite() },
        fileSize = o.optLong("fileSize"), lastPositionSec = o.optDouble("lastPositionSec", 0.0).takeIf { it.isFinite() } ?: 0.0,
        extractionMethod = o.optString("extractionMethod"), folderId = o.optStringOrNull("folderId"),
        subtitleFiles = o.optJSONObject("subtitleFiles")?.let { j ->
            buildMap { j.keys().forEach { k -> put(k, j.getString(k)) } }
        } ?: emptyMap(),
        subtitleTargetLang = o.optStringOrNull("subtitleTargetLang"),
        subtitleTracks = o.optJSONObject("subtitleTracks")?.let { j -> buildMap { j.keys().forEach { k -> put(k, j.getString(k)) } } } ?: emptyMap(),
        dubbedAudioPath = o.optStringOrNull("dubbedAudioPath"),
        dubbedInfo = o.optJSONObject("dubbedInfo")?.let { d ->
            d.optDouble("totalDuration").takeIf { it.isFinite() && it > 0 }?.let {
                DubbedInfo(d.optString("provider"), d.optString("voice"), d.optString("language"), d.optLong("createdAt"), it,
                    d.optBoolean("partial"), d.optJSONArray("spokenMs")?.let { a -> List(a.length()) { i -> a.optLong(i) } } ?: emptyList())
            }
        }, lastPlayedAt = o.optLong("lastPlayedAt")
    )

    private fun JSONObject.optStringOrNull(k: String): String? =
        if (!has(k) || isNull(k)) null else optString(k).takeIf { it.isNotEmpty() }

    private companion object {
        val RESTORED_DIRECTORY = Regex("restore-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}
