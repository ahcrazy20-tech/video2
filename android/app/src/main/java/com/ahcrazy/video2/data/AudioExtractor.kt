package com.ahcrazy.video2.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.ahcrazy.video2.core.media.AudioChoice
import com.ahcrazy.video2.core.media.AudioTrackInfo
import com.ahcrazy.video2.core.media.AudioTrackPolicy
import com.ahcrazy.video2.core.util.SubtitleText
import java.io.File
import java.nio.ByteBuffer

/** One piece of the audio track; offsetSec is where it starts inside the video. */
data class AudioPart(val file: File, val offsetSec: Double)

/**
 * Copies the audio track into small m4a parts so long videos stay under the transcription
 * upload limit. Reads normal files and downloaded HLS folders (index.m3u8 + segments).
 * It only reads the saved video; it never changes it.
 */
object AudioExtractor {
    private const val MAX_PART_US = 10 * 60 * 1_000_000L
    private const val MAX_PART_BYTES = 20L * 1024 * 1024

    fun extract(input: File, outDir: File, choice: AudioChoice? = null, checkCancelled: () -> Unit): List<AudioPart> =
        extractParts(input, outDir, MAX_PART_US, MAX_PART_BYTES, checkCancelled, choice = choice)

    /** Big parts (about 15 minutes) for Gemini, which counts requests, not minutes; small enough to stay under its 20 MB request cap. */
    fun extractLarge(input: File, outDir: File, choice: AudioChoice? = null, checkCancelled: () -> Unit): List<AudioPart> =
        extractParts(input, outDir, 15 * 60 * 1_000_000L, 13L * 1024 * 1024, checkCancelled, choice = choice)

    /** The whole audio track as one m4a file (for «صوت فقط»); the result is a single part. */
    fun extractWhole(input: File, outDir: File, choice: AudioChoice? = null, checkCancelled: () -> Unit): AudioPart =
        extractParts(input, outDir, Long.MAX_VALUE, Long.MAX_VALUE, checkCancelled, choice = choice).first()

    /** Just the audio between [fromSec] and [toSec] (one small file), for re-transcribing a stretch the first pass left empty. */
    fun extractWindow(input: File, outDir: File, fromSec: Double, toSec: Double, choice: AudioChoice? = null, checkCancelled: () -> Unit): AudioPart? =
        runCatching {
            extractParts(input, outDir, Long.MAX_VALUE, Long.MAX_VALUE, checkCancelled, choice = choice,
                fromUs = (fromSec * 1_000_000).toLong(), toUs = (toSec * 1_000_000).toLong()).firstOrNull()
        }.getOrNull()

    /** The audio track to read: the first one, unless the file carries several languages and [choice] says which one matters. */
    private fun pickAudioTrack(extractor: MediaExtractor, choice: AudioChoice?): Int? {
        val infos = (0 until extractor.trackCount).mapNotNull { i ->
            val format = extractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) null
            else AudioTrackInfo(i, if (format.containsKey(MediaFormat.KEY_LANGUAGE)) format.getString(MediaFormat.KEY_LANGUAGE) else null,
                if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0)
        }
        val picked = AudioTrackPolicy.pick(infos, choice)
        if (picked != null && infos.size > 1 && picked != infos.first().index) {
            val chosen = infos.first { it.index == picked }
            DiagLog.log("transcribe", "audio: the file has ${infos.size} audio tracks (${infos.joinToString { it.language ?: "?" }}), reading track ${picked} (${chosen.language ?: "?"})")
        }
        return picked
    }

    private fun extractParts(input: File, outDir: File, maxPartUs: Long, maxPartBytes: Long, checkCancelled: () -> Unit,
                             fromUs: Long = 0L, toUs: Long = Long.MAX_VALUE, choice: AudioChoice? = null): List<AudioPart> {
        outDir.mkdirs()
        // Playlists are joined into one file by HlsAudioJoin before they get here; the platform must never open one itself.
        if (input.extension.equals("m3u8", ignoreCase = true)) throw IllegalStateException("قائمة HLS لازم تتجمع في ملف صوت واحد الأول")
        val isPlaylist = false
        val sources = listOf(input)

        val parts = mutableListOf<AudioPart>()
        var muxer: MediaMuxer? = null
        var track = 0
        var partStartUs = 0L
        var partBytes = 0L
        var lastInPartUs = -1L
        var sourceBaseUs = 0L
        val buffer = ByteBuffer.allocate(1024 * 1024)
        val info = MediaCodec.BufferInfo()

        fun closePart() {
            muxer?.let { m -> try { m.stop() } finally { m.release() } }
            muxer = null
        }

        try {
            for (source in sources) {
                checkCancelled()
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(source.absolutePath)
                    val index = pickAudioTrack(extractor, choice) ?: throw IllegalStateException("الملف مفيهوش مسار صوت قابل للاستخراج")
                    extractor.selectTrack(index)
                    val format = extractor.getTrackFormat(index)
                    // HLS segments may restart their clock, so time each one from its first sample.
                    val firstUs = if (isPlaylist) extractor.sampleTime else 0L
                    var previousUs = -1L
                    var frameUs = 23_000L
                    var endUs = sourceBaseUs
                    while (true) {
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break
                        val timeUs = sourceBaseUs + (extractor.sampleTime - firstUs).coerceAtLeast(0)
                        if (previousUs in 0 until timeUs) frameUs = timeUs - previousUs
                        previousUs = timeUs
                        if (timeUs < fromUs) { extractor.advance(); continue }
                        if (timeUs > toUs) break
                        endUs = maxOf(endUs, timeUs + frameUs)

                        if (muxer != null && (timeUs - partStartUs >= maxPartUs || partBytes + size > maxPartBytes)) {
                            closePart()
                            checkCancelled()
                        }
                        if (muxer == null) {
                            val file = File(outDir, "part-%03d.m4a".format(java.util.Locale.US, parts.size))
                            val created = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                            muxer = created
                            track = created.addTrack(format)
                            created.start()
                            partStartUs = timeUs; partBytes = 0; lastInPartUs = -1
                            parts += AudioPart(file, timeUs / 1_000_000.0)
                        }
                        lastInPartUs = maxOf(timeUs - partStartUs, lastInPartUs + 1)
                        info.set(0, size, lastInPartUs,
                            if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer!!.writeSampleData(track, buffer, info)
                        partBytes += size
                        extractor.advance()
                    }
                    if (isPlaylist) sourceBaseUs = endUs
                } finally {
                    extractor.release()
                }
            }
            closePart()
        } catch (e: Throwable) {
            runCatching { closePart() }
            throw e
        }
        if (parts.isEmpty()) throw IllegalStateException("مفيش صوت اتقرأ من الفيديو")
        return parts
    }
}
