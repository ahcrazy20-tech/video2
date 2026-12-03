package com.ahcrazy.video2.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Fallback for a video the platform's MediaExtractor cannot open ("Failed to instantiate extractor"): Media3 reads many
 * more containers (Matroska, WebM, TS, FLV, odd MP4s) and writes just the audio as AAC in an m4a file, which the normal
 * audio extraction then reads.
 */
internal object AudioTranscode {
    suspend fun toM4a(context: Context, input: File, output: File): File {
        output.parentFile?.mkdirs()
        val partial = File(output.path + ".part").also { it.delete() }
        try {
            withContext(Dispatchers.Main) {
                val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input))).setRemoveVideo(true).build()
                suspendCancellableCoroutine<Unit> { cont ->
                    val transformer = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                if (cont.isActive) cont.resume(Unit)
                            }
                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                if (cont.isActive) cont.resumeWithException(exportException)
                            }
                        }).build()
                    cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
                    transformer.start(item, partial.absolutePath)
                }
            }
            if (!partial.renameTo(output) || output.length() <= 0) throw IllegalStateException("تحويل الصوت ما اكتملش")
            return output
        } finally { partial.delete() }
    }
}
