package com.ahcrazy.video2.data.dubbing

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What «تصدير الدبلجة» can hand out for a dubbed video. */
internal enum class DubExportKind { AUDIO, VIDEO, SRT }

/** Safe file stem for a title: letters, digits, spaces, dash and underscore only. */
internal fun exportStem(title: String, fallback: String): String =
    title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(60).ifBlank { fallback }

/** The saved dubbed track and, if wanted, the video with that track instead of the original voices. */
internal object DubExport {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "export-dub").apply { mkdirs() }

    /** A shareable copy of the dubbed audio (WAV). The library file itself is never handed out. */
    suspend fun audio(ctx: Context, video: SavedVideo): File = withContext(Dispatchers.IO) {
        val src = video.dubbedAudioPath?.let(::File)?.takeIf { it.isFile } ?: throw IllegalStateException("مفيش دبلجة محفوظة")
        File(dir(ctx), exportStem(video.title, "dub") + "-dub.wav").also { src.copyTo(it, overwrite = true) }
    }

    /**
     * The video with the dubbed track. A finished dub replaces the original audio; a partial one (some lines not spoken yet)
     * is mixed with the original audio so the unspoken parts are not silent. When the device already separated the music and
     * effects of a finished dub, they are mixed in under the new voices instead of being lost.
     */
    suspend fun video(ctx: Context, video: SavedVideo, music: File? = null, onProgress: (Int) -> Unit): File {
        val saved = File(video.localPath)
        if (!saved.isFile) throw IllegalStateException("ملف الفيديو مش موجود. نزّله تاني.")
        // A downloaded HLS folder is joined into one file first (kept in the cache, reused by the next export).
        val hlsDir = File(ctx.cacheDir, "dub-hls/${video.id}")
        val isHls = com.ahcrazy.video2.data.HlsAudioJoin.isPlaylist(saved)
        if (video.kind == MediaKind.DASH || saved.extension.equals("mpd", true)) throw IllegalStateException("التصدير بيشتغل على ملف فيديو واحد (مش DASH)")
        val source = if (!isHls) saved else withContext(Dispatchers.IO) {
            try { com.ahcrazy.video2.data.HlsAudioJoin.resolve(saved, hlsDir, true) { } }
            catch (e: Exception) { throw IllegalStateException("ما قدرناش نجهّز فيديو HLS للتصدير: ${e.message}") }
        }
        val originalSound = if (!isHls) saved else withContext(Dispatchers.IO) {
            runCatching { com.ahcrazy.video2.data.HlsAudioJoin.resolve(saved, hlsDir, false) { } }.getOrDefault(source)
        }
        val track = video.dubbedAudioPath?.let(::File)?.takeIf { it.isFile } ?: throw IllegalStateException("مفيش دبلجة محفوظة")
        val mix = video.dubbedInfo?.partial == true
        val out = File(dir(ctx), exportStem(video.title, "video") + "-dubbed.mp4")
        val partial = File(dir(ctx), out.name + ".part")
        partial.delete()
        try {
            withContext(Dispatchers.Main) {
                val picture = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source))).setRemoveAudio(true).build()
                val dub = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(track))).build()
                val sequences = mutableListOf(EditedMediaItemSequence(picture), EditedMediaItemSequence(dub))
                if (mix) sequences += EditedMediaItemSequence(
                    EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(originalSound))).setRemoveVideo(true).build())
                if (!mix && music != null && music.isFile && music.length() > 44) sequences += EditedMediaItemSequence(
                    EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(music))).build())
                val composition = Composition.Builder(sequences).build()
                coroutineScope {
                    var transformer: Transformer? = null
                    val ticker = launch {
                        val holder = ProgressHolder()
                        while (isActive) {
                            val t = transformer
                            if (t != null && t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                            delay(500)
                        }
                    }
                    try {
                        suspendCancellableCoroutine<Unit> { cont ->
                            val created = Transformer.Builder(ctx).setVideoMimeType(MimeTypes.VIDEO_H264)
                                .addListener(object : Transformer.Listener {
                                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                        if (cont.isActive) cont.resume(Unit)
                                    }
                                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                        if (cont.isActive) cont.resumeWithException(exportException)
                                    }
                                }).build()
                            transformer = created
                            cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { created.cancel() } }
                            created.start(composition, partial.absolutePath)
                        }
                    } finally { ticker.cancel() }
                }
            }
            if (!partial.renameTo(out) || out.length() <= 0) throw IllegalStateException("ما قدرناش نحفظ الفيديو المدبلج")
            return out
        } finally { partial.delete() }
    }

    fun share(ctx: Context, file: File, mime: String, title: String): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(ctx.contentResolver, title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(send, title))
        true
    }.getOrDefault(false)
}
