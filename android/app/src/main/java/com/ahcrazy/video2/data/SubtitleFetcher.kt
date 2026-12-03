package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.core.util.SubtitleTrack
import com.ahcrazy.video2.core.util.SubtitleTracks
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Downloads the subtitle tracks the user picked on the page and saves them with the video. Every failure only skips that track. */
internal object SubtitleFetcher {
    private const val MAX_BYTES = 6L * 1024 * 1024
    private const val MAX_PIECES = 400
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS).followRedirects(true).build()

    private fun text(url: String, referer: String?): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) throw IOException("bad subtitle link")
        val req = Request.Builder().url(url).apply { referer?.takeIf { it.startsWith("http") }?.let { header("Referer", it) } }.build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            val body = res.body ?: throw IOException("empty")
            if (body.contentLength() > MAX_BYTES) throw IOException("too large")
            val bytes = body.source().apply { request(MAX_BYTES + 1) }.buffer.readByteArray()
            if (bytes.size > MAX_BYTES) throw IOException("too large")
            return String(bytes, Charsets.UTF_8)
        }
    }

    /** The cues of one track (blocking; call off the main thread). */
    fun cues(track: SubtitleTrack, referer: String?): List<SubCue> = when (track.format) {
        "hls" -> {
            val playlist = text(track.url, referer)
            val pieces = SubtitleTracks.hlsSegmentUrls(playlist, track.url).take(MAX_PIECES).map { SubtitleTracks.parse(text(it, referer)) }
            SubtitleTracks.mergePieces(pieces)
        }
        else -> SubtitleTracks.parse(text(track.url, referer))
    }

    /**
     * Saves each track as an SRT file under the video's subtitle folder, records them on the video and binds them for
     * dubbing: an Arabic track becomes the translated subtitles, another language the original. A video with no
     * usable track comes back unchanged.
     */
    fun attach(library: LibraryStore, video: SavedVideo, tracks: List<SubtitleTrack>, referer: String?): SavedVideo {
        if (tracks.isEmpty()) return video
        val dir = File(File(library.subtitlesDir, video.id), "tracks").apply { mkdirs() }
        val keys = SubtitleTracks.keysFor(tracks)
        val saved = LinkedHashMap<String, String>()
        tracks.forEachIndexed { i, track ->
            val cues = runCatching { cues(track, referer) }.getOrNull().orEmpty()
            if (cues.isEmpty()) return@forEachIndexed
            val file = File(dir, "${keys[i]}.srt")
            runCatching { file.writeText(SrtCodec.write(cues, "original")) }.onSuccess { saved[keys[i]] = file.absolutePath }
        }
        if (saved.isEmpty()) return video
        return video.copy(subtitleTracks = saved, subtitleFiles = bind(video.subtitleFiles, saved), subtitleTargetLang = bindTarget(video.subtitleTargetLang, saved))
    }

    internal fun bind(existing: Map<String, String>, tracks: Map<String, String>): Map<String, String> {
        val arabic = tracks.entries.firstOrNull { it.key == "ar" || it.key.startsWith("ar-") }
        val other = tracks.entries.firstOrNull { it !== arabic }
        return existing.toMutableMap().apply {
            if (arabic != null) put("target", arabic.value)
            when {
                other != null -> put("orig", other.value)
                arabic != null && "orig" !in this -> put("orig", arabic.value)
            }
        }
    }

    internal fun bindTarget(current: String?, tracks: Map<String, String>): String? =
        if (tracks.keys.any { it == "ar" || it.startsWith("ar-") }) "ar" else current
}
