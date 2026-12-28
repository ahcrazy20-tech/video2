package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.net.CohereStt
import com.ahcrazy.video2.data.offline.MAX_LOCAL_SECONDS
import com.ahcrazy.video2.data.offline.SAMPLE_RATE
import com.ahcrazy.video2.data.offline.decodeLocalPcmBounded
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sqrt

/**
 * Cohere takes flac, mp3, ogg or wav of at most 25 MB, not the m4a parts the app cuts for its other engines. A part is decoded to
 * 16 kHz mono PCM and written as one or more wav windows of at most 12 minutes, each cut at a quiet moment. The caller deletes the files.
 */
internal object CohereAudio {
    class Window(val file: File, val offsetSec: Double)

    private const val BYTES_PER_SEC = SAMPLE_RATE * 2

    fun windows(audio: File, check: () -> Unit): List<Window> {
        val dir = audio.absoluteFile.parentFile ?: throw IllegalStateException("مفيش مجلد أشتغل فيه")
        val pcm = File(dir, audio.name + ".cohere.pcm")
        val made = ArrayList<Window>()
        try {
            decodeLocalPcmBounded(audio, pcm, MAX_LOCAL_SECONDS, check)
            val totalSec = pcm.length() / BYTES_PER_SEC.toDouble()
            if (totalSec < 0.5) return emptyList()
            val cuts = RandomAccessFile(pcm, "r").use { raf -> CohereStt.cuts(totalSec) { from, len -> rms(raf, from, len) } }
            val edges = listOf(0.0) + cuts + totalSec
            edges.zipWithNext().forEachIndexed { i, (from, to) ->
                check()
                made += Window(writeWav(pcm, File(dir, "${audio.name}.cohere-$i.wav"), from, to), from)
            }
            return made
        } catch (e: Throwable) {
            made.forEach { it.file.delete() }
            throw e
        } finally { pcm.delete() }
    }

    /** How loud [pcm] is (root mean square) from [fromSec] for [lenSec] seconds. */
    private fun rms(raf: RandomAccessFile, fromSec: Double, lenSec: Double): Double {
        val start = (fromSec * SAMPLE_RATE).toLong().coerceAtLeast(0L) * 2
        val bytes = ((lenSec * SAMPLE_RATE).toInt() * 2).coerceAtLeast(2)
        val buffer = ByteArray(bytes)
        raf.seek(start.coerceAtMost(raf.length()))
        val n = raf.read(buffer)
        if (n < 2) return Double.MAX_VALUE
        var sum = 0.0
        var i = 0
        while (i + 1 < n) {
            val v = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort().toInt()
            sum += v.toDouble() * v
            i += 2
        }
        return sqrt(sum / (n / 2))
    }

    /** Copies the samples between [fromSec] and [toSec] of [pcm] into a wav file. */
    private fun writeWav(pcm: File, out: File, fromSec: Double, toSec: Double): File {
        val from = (fromSec * SAMPLE_RATE).toLong() * 2
        val to = minOf((toSec * SAMPLE_RATE).toLong() * 2, pcm.length() / 2 * 2)
        val size = (to - from).coerceAtLeast(0L).toInt()
        out.outputStream().buffered().use { sink ->
            fun int(v: Int) = sink.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
            fun short(v: Int) = sink.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
            sink.write("RIFF".toByteArray()); int(36 + size); sink.write("WAVEfmt ".toByteArray())
            int(16); short(1); short(1); int(SAMPLE_RATE); int(SAMPLE_RATE * 2); short(2); short(16)
            sink.write("data".toByteArray()); int(size)
            RandomAccessFile(pcm, "r").use { raf ->
                raf.seek(from)
                val chunk = ByteArray(64 * 1024)
                var left = size
                while (left > 0) {
                    val n = raf.read(chunk, 0, minOf(chunk.size, left))
                    if (n < 0) break
                    sink.write(chunk, 0, n)
                    left -= n
                }
                // The size in the header is already written: pad with silence if the file ended early.
                if (left > 0) sink.write(ByteArray(left))
            }
        }
        return out
    }
}
