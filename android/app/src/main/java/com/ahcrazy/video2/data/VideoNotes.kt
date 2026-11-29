package com.ahcrazy.video2.data

import android.content.Context
import android.util.AtomicFile
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.SubtitleText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A three-line summary and a few tags for one video. */
data class VideoDigest(val summary: String, val tags: List<String>, val createdAt: Long = System.currentTimeMillis()) {
    /** True when [term] appears in the summary or one of the tags. */
    fun matches(term: String) = summary.contains(term, ignoreCase = true) || tags.any { it.contains(term, ignoreCase = true) }

    companion object {
        /** Reads the AI reply: a JSON object with "summary" and "tags", maybe wrapped in text or code fences. */
        fun parse(raw: String): VideoDigest? {
            val json = jsonObjectIn(raw) ?: return null
            val summary = json.optString("summary").trim()
            if (summary.isEmpty()) return null
            val tags = json.optJSONArray("tags")?.let { array ->
                (0 until array.length()).mapNotNull { array.optString(it).trim().trim('#').takeIf { tag -> tag.isNotEmpty() && tag.length <= 32 } }
            }.orEmpty().distinctBy { it.lowercase() }.take(6)
            return VideoDigest(summary.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(3).joinToString("\n"), tags)
        }
    }
}

/** The first {...} block in a model reply, parsed; null if there is none. */
internal fun jsonObjectIn(raw: String): JSONObject? {
    val start = raw.indexOf('{')
    val end = raw.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    return runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull()
}

/**
 * Summaries and tags for the library. Once a video gets its subtitles the digest is written in the background
 * (one AI call, only if the user saved an AI key and left this on); it can also be requested for one video.
 */
class VideoNotes internal constructor(private val ctx: Context, private val library: LibraryStore,
                                      private val assistant: VideoAssistant, private val settings: AppSettings) {
    private val file = AtomicFile(File(ctx.filesDir, "video-notes.json"))
    private val prefs = ctx.getSharedPreferences("video-notes", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<String>(Channel.UNLIMITED)
    private val queued = mutableSetOf<String>()
    private val _notes = MutableStateFlow(load())
    val notes: StateFlow<Map<String, VideoDigest>> = _notes
    private val _auto = MutableStateFlow(prefs.getBoolean("auto", true))
    /** Write a digest automatically when a video gets its subtitles. */
    val auto: StateFlow<Boolean> = _auto
    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy: StateFlow<Set<String>> = _busy
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    fun setAuto(on: Boolean) { prefs.edit().putBoolean("auto", on).apply(); _auto.value = on }
    fun clearError() { _error.value = null }

    /** Starts watching the library. Videos that already have subtitles are left alone; only new ones get a digest. */
    fun start() {
        scope.launch {
            var known: Set<String>? = null
            library.videos.collect { videos ->
                val withSubs = videos.filter { it.hasSubtitles }.mapTo(mutableSetOf()) { it.id }
                val before = known
                known = withSubs
                if (before == null || !_auto.value) return@collect
                for (id in withSubs - before) if (id !in _notes.value) request(id)
                // Forget digests of deleted videos.
                val alive = videos.mapTo(mutableSetOf()) { it.id }
                if (_notes.value.keys.any { it !in alive }) {
                    _notes.value = _notes.value.filterKeys { it in alive }
                    save()
                }
            }
        }
        scope.launch {
            for (id in queue) {
                val video = library.byId(id)
                if (video != null) generate(video)
                synchronized(queued) { queued.remove(id) }
            }
        }
    }

    /** Queues one video (or does nothing if it is already queued). */
    fun request(id: String) {
        if (synchronized(queued) { queued.add(id) }) queue.trySend(id)
    }

    private suspend fun generate(video: SavedVideo) {
        _busy.value = _busy.value + video.id
        try {
            val cues = withContext(Dispatchers.IO) { SubtitleText.load(video.subtitleFiles) }
            if (cues.isEmpty()) throw IllegalStateException("الفيديو ده ملوش نص ترجمة")
            val digest = assistant.digest(cues, language = "Arabic")
            _notes.value = _notes.value + (video.id to digest)
            save()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A missing key or a limit is normal for an optional feature; only a manual request shows it.
            _error.value = e.message
        } finally {
            _busy.value = _busy.value - video.id
        }
    }

    @Synchronized private fun save() {
        val root = JSONObject()
        for ((id, d) in _notes.value) {
            root.put(id, JSONObject().put("summary", d.summary).put("tags", JSONArray(d.tags)).put("createdAt", d.createdAt))
        }
        val out = file.startWrite()
        try { out.write(root.toString().toByteArray()); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out) }
    }

    private fun load(): Map<String, VideoDigest> = runCatching {
        val root = JSONObject(file.readFully().toString(Charsets.UTF_8))
        root.keys().asSequence().mapNotNull { id ->
            val o = root.optJSONObject(id) ?: return@mapNotNull null
            val tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            id to VideoDigest(o.optString("summary"), tags, o.optLong("createdAt"))
        }.toMap()
    }.getOrDefault(emptyMap())
}

/** One AI call on a sample of the transcript (at most three parts, spread over the video). */
internal suspend fun VideoAssistant.digest(cues: List<com.ahcrazy.video2.core.model.SubCue>, language: String): VideoDigest {
    val chunks = chunksOf(cues)
    val sample = if (chunks.size <= 3) chunks else listOf(chunks.first(), chunks[chunks.size / 2], chunks.last())
    val task = guard + "Write in $language. Reply with ONLY a JSON object: " +
        "{\"summary\": \"exactly three short lines separated by newlines\", \"tags\": [\"3 to 6 short tags: the topics, then the spoken language of the video\"]}. " +
        "No markdown."
    val reply = complete(task, sample.joinToString("\n…\n"))
    return VideoDigest.parse(reply) ?: throw IllegalStateException("الذكاء الاصطناعي رجّع رد مش مفهوم. جرّب تاني.")
}
