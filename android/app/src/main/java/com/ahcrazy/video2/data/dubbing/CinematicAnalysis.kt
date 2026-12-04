package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.core.dubbing.CinematicFx
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.LineFx
import com.ahcrazy.video2.core.dubbing.OriginalFeatures
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.offline.SAMPLE_RATE
import com.ahcrazy.video2.data.offline.decodeLocalPcmBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** Reads the original sound of a saved video (on this phone only) and works out each line's room, distance and loudness. */
internal object CinematicAnalysis {
    suspend fun profile(context: Context, video: SavedVideo, plan: DubPlan): Map<Int, LineFx> = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        if (video.kind == MediaKind.HLS || video.kind == MediaKind.DASH) return@withContext emptyMap()
        val file = File(video.localPath)
        if (!file.isAbsolute || !file.isFile || file.extension.lowercase() in setOf("m3u8", "mpd")) return@withContext emptyMap()
        val pcm = File.createTempFile("kadr-fx-", ".pcm", context.cacheDir)
        try {
            val seconds = (plan.frames / com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE + 120).toInt().coerceIn(60, 12 * 3600)
            decodeLocalPcmBounded(file, pcm, seconds, { ctx.ensureActive() })
            CinematicFx.analyse(features(pcm) { ctx.ensureActive() }, plan)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagLog.log("dub", "cinematic analysis skipped", e); emptyMap() }
        finally { pcm.delete() }
    }

    /** 16 kHz mono 16-bit PCM, read in blocks of 10 ms. */
    internal fun features(pcm: File, check: () -> Unit): OriginalFeatures {
        val frame = SAMPLE_RATE * OriginalFeatures.FRAME_MS / 1000
        val count = (pcm.length() / 2 / frame).toInt()
        val rms = FloatArray(count); val bright = FloatArray(count)
        RandomAccessFile(pcm, "r").use { f ->
            val block = ByteArray(frame * 2 * 100)
            var index = 0
            var prev = 0f
            while (index < count) {
                check()
                val frames = minOf(100, count - index)
                f.readFully(block, 0, frames * frame * 2)
                val buf = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
                for (k in 0 until frames) {
                    var s = 0.0; var d = 0.0
                    for (j in 0 until frame) {
                        val v = buf.getShort((k * frame + j) * 2) / 32768f
                        s += v * v; val diff = v - prev; d += diff * diff; prev = v
                    }
                    rms[index + k] = sqrt(s / frame).toFloat()
                    bright[index + k] = sqrt(d / frame).toFloat()
                }
                index += frames
            }
        }
        return OriginalFeatures(rms, bright)
    }
}
