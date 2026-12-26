package com.ahcrazy.video2.data

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.MediaExtractorCompat
import androidx.media3.extractor.text.CueDecoder
import com.ahcrazy.video2.core.media.EmbeddedCue
import com.ahcrazy.video2.core.media.EmbeddedSubtitlePolicy
import com.ahcrazy.video2.core.media.EmbeddedTrack
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.LangCodes
import java.io.File
import java.nio.ByteBuffer

/** The transcript found inside a video file: [language] is a two-letter code, [trackCount] how many text tracks the file holds. */
data class EmbeddedTranscript(val cues: List<SubCue>, val language: String, val trackCount: Int)

/**
 * Reads the subtitle tracks stored inside a video (Matroska and MP4 files from a disc or a release often carry several languages)
 * with Media3's own extractors, which also parse SubRip, ASS/SSA, WebVTT and 3GPP text into plain lines. Only text tracks are
 * selected, so the video and audio samples are skipped as the file is read once from start to end. Picture subtitles (PGS, VobSub)
 * are not text and are ignored. Anything unexpected gives null and the video is transcribed as before.
 */
internal object EmbeddedSubtitles {
    private const val MAX_SAMPLE_BYTES = 512 * 1024
    private const val TIME_LIMIT_MS = 4 * 60_000L
    private val containers = setOf("mkv", "mka", "webm", "mp4", "m4v", "mov", "3gp", "ts", "m2ts")

    /**
     * The best embedded transcript for a job: a dialogue track in the language the user named, or (with "auto") one in the language
     * of the audio, then the longest. [target] is the language of the translation, never used as a source. Blocking: call from IO.
     */
    fun transcript(context: Context, file: File, source: String?, target: String?, knownDurationSec: Double?, checkCancelled: () -> Unit): EmbeddedTranscript? {
        if (!file.isFile || file.extension.lowercase() !in containers) return null
        val found = runCatching { read(context, file, checkCancelled) }
            .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException || it is InterruptedException) throw it
                DiagLog.log("transcribe", "embedded subtitles: could not read ${file.name}: ${it.message?.take(120) ?: it.javaClass.simpleName}") }
            .getOrNull() ?: return null
        val duration = knownDurationSec?.takeIf { it > 0 } ?: found.durationSec
        val track = EmbeddedSubtitlePolicy.choose(found.tracks, source, target, found.spoken, duration)
        DiagLog.log("transcribe", "embedded subtitles: ${found.tracks.size} text track(s) " +
            "(${found.tracks.joinToString { "${it.language.ifEmpty { "?" }}:${it.cues.size}" }}), " +
            (track?.let { "using ${it.language} with ${it.cues.size} lines instead of transcribing" } ?: "none fits (language, dialogue length), transcribing"))
        return track?.let { EmbeddedTranscript(it.cues, it.language, found.tracks.size) }
    }

    private class Found(val tracks: List<EmbeddedTrack>, val durationSec: Double, val spoken: String)

    private fun read(context: Context, file: File, checkCancelled: () -> Unit): Found? {
        val extractor = MediaExtractorCompat(context)
        try {
            extractor.setDataSource(Uri.fromFile(file), 0L)
            val textTracks = ArrayList<Pair<Int, String>>()
            var durationUs = 0L
            var spoken = ""
            var audioSeen = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                val language = if (format.containsKey(MediaFormat.KEY_LANGUAGE)) LangCodes.twoLetter(format.getString(MediaFormat.KEY_LANGUAGE)) else ""
                if (format.containsKey(MediaFormat.KEY_DURATION)) durationUs = maxOf(durationUs, format.getLong(MediaFormat.KEY_DURATION))
                when {
                    mime == MimeTypes.APPLICATION_MEDIA3_CUES -> textTracks += i to language
                    mime.startsWith("audio/") && !audioSeen -> { audioSeen = true; spoken = language }
                }
            }
            // The track list is known from the header: a file with no text track costs nothing more.
            if (textTracks.isEmpty()) return null
            textTracks.forEach { extractor.selectTrack(it.first) }
            val decoder = CueDecoder()
            val buffer = ByteBuffer.allocate(MAX_SAMPLE_BYTES)
            val raw = HashMap<Int, ArrayList<EmbeddedCue>>()
            val started = System.currentTimeMillis()
            var samples = 0
            while (true) {
                if (samples++ % 64 == 0) {
                    checkCancelled()
                    if (System.currentTimeMillis() - started > TIME_LIMIT_MS) return null
                }
                val track = extractor.sampleTrackIndex
                if (track < 0) break
                val timeUs = extractor.sampleTime
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val bytes = ByteArray(size).also { buffer.get(it) }
                val timed = decoder.decode(timeUs, bytes)
                val text = timed.cues.mapNotNull { it.text?.toString()?.trim()?.takeIf(String::isNotEmpty) }.joinToString("\n")
                val start = timeUs / 1_000_000.0
                // A sample with no text still matters: it ends the line before it (mov_text writes an empty sample for each gap).
                val end = if (timed.durationUs != C.TIME_UNSET && timed.durationUs > 0) start + timed.durationUs / 1_000_000.0 else null
                raw.getOrPut(track) { ArrayList() } += EmbeddedCue(start, end, text)
                extractor.advance()
            }
            val tracks = textTracks.map { (index, language) -> EmbeddedTrack(index, language, EmbeddedSubtitlePolicy.toCues(raw[index].orEmpty())) }
                .filter { it.cues.isNotEmpty() }
            val duration = if (durationUs > 0) durationUs / 1_000_000.0 else 0.0
            return Found(tracks, duration, spoken)
        } finally {
            runCatching { extractor.release() }
        }
    }
}
