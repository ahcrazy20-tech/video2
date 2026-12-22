package com.ahcrazy.video2.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SrtCodec
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** «تصدير بالترجمة»: an SRT file, a video + SRT bundle to share, or the subtitles burned into a new video. */
internal object SubtitleExport {
    /** "translated", "original" or "bilingual", as [SrtCodec.write] understands them. */
    fun writeSrt(ctx: Context, video: SavedVideo, cues: List<SubCue>, mode: String): File {
        val dir = File(ctx.cacheDir, "export-srt").apply { mkdirs() }
        val safe = video.title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(60).ifBlank { "subtitles" }
        return File(dir, "$safe-$mode.srt").also { it.writeText(SrtCodec.write(cues, mode)) }
    }

    /** Opens the share sheet with the SRT and, if asked, the video file next to it. */
    fun share(ctx: Context, video: SavedVideo, srt: File, withVideo: Boolean): Boolean = runCatching {
        val files = buildList {
            if (withVideo) {
                val file = File(video.localPath)
                if (!file.isFile || video.kind == MediaKind.HLS) return false
                add(file)
            }
            add(srt)
        }
        val uris = ArrayList(files.map { FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", it) })
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = ClipData.newRawUri(video.title, uris.first()).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, video.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    /**
     * Burns the subtitles into a copy of the video (re-encoded on the phone, so it takes a while) and adds the
     * copy to the library. Throws if the phone's encoder refuses.
     */
    suspend fun burn(ctx: Context, library: LibraryStore, video: SavedVideo, cues: List<SubCue>, bilingual: Boolean,
                     titleSuffix: String, onProgress: (Int) -> Unit,
                     sourceOverride: File? = null, textScale: Float = 1f,
                     topCues: List<SubCue> = emptyList(), placed: List<Placement> = emptyList()): SavedVideo {
        val source = sourceOverride ?: File(video.localPath)
        if (!source.isFile || (sourceOverride == null && video.kind == MediaKind.HLS)) throw IllegalStateException("الدمج بيشتغل على ملف فيديو واحد (مش HLS)")
        val height = withContext(Dispatchers.IO) { displayHeight(source) }
        val id = UUID.randomUUID().toString()
        val output = File(library.videosDir, "$id.mp4")
        val partial = File(library.videosDir, "$id.burning")
        try {
            withContext(Dispatchers.Main) {
                val overlay = CueOverlay(cues, bilingual, relativeSize = height * 0.05f * textScale / TextOverlay.TEXT_SIZE_PIXELS,
                    settings = OverlaySettings.Builder().setBackgroundFrameAnchor(0f, -0.85f).setOverlayFrameAnchor(0f, 0f).build())
                // Translated signs and on-screen text go at the top, so they never cover the dialogue at the bottom.
                // Texts with a known place are drawn where they are in the picture (one overlay per spot); the rest go at the top.
                val spots = placed.groupBy { (it.x / 100) to (it.y / 100) }.entries.sortedByDescending { it.value.size }.take(10)
                val inPlace = spots.mapIndexed { n, (_, list) ->
                    val x = list.map { it.x }.average().toFloat() / 1000f * 2f - 1f
                    val y = 1f - list.map { it.y }.average().toFloat() / 1000f * 2f
                    val spotCues = list.sortedBy { it.start }.mapIndexed { i, p -> SubCue(i, p.start, p.end, original = p.text, translated = p.text) }
                    CueOverlay(spotCues, false, relativeSize = height * 0.04f * textScale / TextOverlay.TEXT_SIZE_PIXELS,
                        settings = OverlaySettings.Builder().setBackgroundFrameAnchor(x.coerceIn(-0.9f, 0.9f), y.coerceIn(-0.9f, 0.9f)).setOverlayFrameAnchor(0f, 0f).build())
                }
                val placedTexts = spots.flatMap { it.value }.map { it.text }.toSet()
                // A top cue is dropped only when every one of its lines is already drawn in place.
                val restTop = if (placedTexts.isEmpty()) topCues else topCues.filter { cue ->
                    cue.translated.ifBlank { cue.original }.lines().any { it.isNotBlank() && it !in placedTexts } }
                val layers = ImmutableList.builder<TextureOverlay>().add(overlay).apply {
                    inPlace.forEach { add(it) }
                    if (restTop.isNotEmpty()) add(CueOverlay(restTop, false, relativeSize = height * 0.04f * textScale / TextOverlay.TEXT_SIZE_PIXELS,
                        settings = OverlaySettings.Builder().setBackgroundFrameAnchor(0f, 0.85f).setOverlayFrameAnchor(0f, 0f).build()))
                }.build()
                val effects = Effects(emptyList(), listOf(OverlayEffect(layers)))
                val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source))).setEffects(effects).build()
                coroutineScope {
                    var transformer: Transformer? = null
                    val progress = launch {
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
                            created.start(item, partial.absolutePath)
                        }
                    } finally {
                        progress.cancel()
                    }
                }
            }
            if (!partial.renameTo(output) || output.length() <= 0) throw IllegalStateException("ما قدرناش نحفظ الفيديو بالترجمة")
            val saved = SavedVideo(id = id, title = video.title + titleSuffix, sourceUrl = video.sourceUrl, pageUrl = video.pageUrl,
                localPath = output.absolutePath, kind = MediaKind.MP4, durationSec = video.durationSec, fileSize = output.length(),
                extractionMethod = "subtitles-burned", folderId = video.folderId)
            library.add(saved)
            return saved
        } catch (e: Exception) {
            output.delete()
            throw e
        } finally {
            partial.delete()
        }
    }

    /** Height of the picture as the viewer sees it (a phone video recorded upright stores its size sideways). */
    private fun displayHeight(file: File): Int {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(file.absolutePath)
            val w = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 720
            val h = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1280
            val rotation = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) w else h
        } catch (_: Exception) { 720 } finally { reader.release() }
    }

    /** White text on a dark box near the bottom; one cue is shown from its start to its end. */
    private class CueOverlay(cues: List<SubCue>, private val bilingual: Boolean, private val relativeSize: Float,
                             private val settings: OverlaySettings) : TextOverlay() {
        private val sorted = cues.sortedBy { it.startSec }
        private val built = HashMap<Int, SpannableString>()
        // A real space: an empty text would make a zero-width bitmap.
        private val blank = SpannableString(" ")

        override fun getText(presentationTimeUs: Long): SpannableString {
            val t = presentationTimeUs / 1_000_000.0
            val cue = sorted.firstOrNull { t >= it.startSec && t < it.endSec } ?: return blank
            // The same instance for the whole cue, so the bitmap is drawn once per cue and not per frame.
            return built.getOrPut(cue.index) { spannable(cue) }
        }

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings

        private fun spannable(cue: SubCue): SpannableString {
            val text = (if (bilingual) listOf(cue.original, cue.translated).filter { it.isNotBlank() }.joinToString("\n")
                else cue.translated.ifBlank { cue.original }).trim()
            if (text.isEmpty()) return blank
            return SpannableString(text).apply {
                setSpan(RelativeSizeSpan(relativeSize), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(Color.WHITE), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(BackgroundColorSpan(0xB3000000.toInt()), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}
