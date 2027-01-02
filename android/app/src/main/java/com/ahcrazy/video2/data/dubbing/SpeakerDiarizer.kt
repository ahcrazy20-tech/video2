package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.Fbank
import com.ahcrazy.video2.core.dubbing.MAX_DUB_SECONDS
import com.ahcrazy.video2.core.dubbing.PitchGender
import com.ahcrazy.video2.core.dubbing.SpeakerCluster
import com.ahcrazy.video2.core.dubbing.readPcm16
import com.ahcrazy.video2.core.dubbing.storedDirection
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.offline.decodeLocalPcmBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Tells who speaks each line from the voices themselves, on the phone: every line's sound goes through a small speaker model,
 * lines that sound alike are grouped into speakers, and each speaker's pitch gives male or female. The result is saved as the
 * dubbing notes next to the subtitles, so the dub neither uploads the audio nor spends Gemini requests to find the speakers.
 */
internal object SpeakerDiarizer {
    private const val MIN_SAMPLES = 16_000          // under one second of speech is not judged
    private const val MAX_SECONDS = 10
    private const val MAX_CLIPS = 2_500

    /** Writes the notes when the model is on the phone and the subtitles have none yet. Returns true when notes were written. */
    suspend fun ensureNotes(context: Context, source: DubSource, media: GeminiDubMedia,
                            notes: File = StoredAnalysisFile.forSubtitle(source.file),
                            progress: suspend (Int, Int) -> Unit = { _, _ -> },
                            onUncertain: (Set<Int>) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        if (!SpeakerModel.isReady(ctx)) return@withContext false
        if (storedDirection(source.plan, StoredAnalysisFile.read(notes)) != null) return@withContext false
        val job = currentCoroutineContext()
        val pcm = File.createTempFile("kadr-spk-", ".pcm", ctx.cacheDir)
        var embedder: SupertonicRemoteEmbedder? = null
        try {
            progress(0, source.plan.lines.size)
            decodeLocalPcmBounded(media.file, pcm, MAX_DUB_SECONDS, job::ensureActive)
            // The model runs in the voice process: a crash in the native runtime must not end the app.
            val remote = SupertonicRemoteEmbedder(ctx).also { embedder = it }
            val lines = source.plan.lines
            val embeddings = ArrayList<FloatArray?>(lines.size)
            val weights = ArrayList<Double>(lines.size)
            lines.forEachIndexed { i, line ->
                job.ensureActive()
                val from = line.start * Fbank.RATE / DUB_SAMPLE_RATE
                val seconds = ((line.end - line.start).toDouble() / DUB_SAMPLE_RATE)
                weights.add(seconds)
                val count = (seconds * Fbank.RATE).toInt().coerceAtMost(MAX_SECONDS * Fbank.RATE)
                embeddings.add(if (i >= MAX_CLIPS || count < MIN_SAMPLES) null else remote.embed(readPcm16(pcm, from, count), job::ensureActive))
                if (i == 0 || (i + 1) % 10 == 0 || i + 1 == lines.size) progress(i + 1, lines.size)
            }
            val texts = lines.map { it.text }
            val starts = lines.map { it.start.toDouble() / DUB_SAMPLE_RATE }
            val ends = lines.map { it.end.toDouble() / DUB_SAMPLE_RATE }
            val who = SpeakerCluster.assign(embeddings, weights, texts = texts, starts = starts, ends = ends)
            if (who.all { it < 0 }) return@withContext false
            onUncertain(lines.indices.filter { embeddings[it] == null }.map { lines[it].number }.toSet())
            val genders = genders(pcm, lines, who, job::ensureActive)
            val cues = lines.mapIndexed { i, line ->
                val s = who[i].coerceAtLeast(0)
                SubCue(i, line.start.toDouble() / DUB_SAMPLE_RATE, line.end.toDouble() / DUB_SAMPLE_RATE, original = line.text,
                    speaker = "d${s + 1}", voice = genders[s].orEmpty())
            }
            StoredAnalysisFile.write(notes, cues)
            DiagLog.log("dub", "on-device speakers: ${who.max() + 1} speakers for ${lines.size} lines")
            true
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { DiagLog.log("dub", "on-device speakers failed", e); false }
        finally { runCatching { embedder?.close() }; pcm.delete() }
    }

    /** "male" or "female" for each speaker from the median pitch of its longest lines; null when the pitch does not say. */
    private fun genders(pcm: File, lines: List<DubLine>, who: IntArray, check: () -> Unit): Map<Int, String?> {
        val out = HashMap<Int, String?>()
        for (s in who.filter { it >= 0 }.toSet()) {
            val mine = who.indices.filter { who[it] == s }.sortedByDescending { lines[it].end - lines[it].start }.take(8)
            val pitches = mine.mapNotNull { i ->
                check()
                val from = lines[i].start * Fbank.RATE / DUB_SAMPLE_RATE
                val count = ((lines[i].end - lines[i].start) * Fbank.RATE / DUB_SAMPLE_RATE).toInt().coerceAtMost(8 * Fbank.RATE)
                if (count < Fbank.RATE) null else PitchGender.medianPitchHz(readPcm16(pcm, from, count))
            }.sorted()
            out[s] = pitches.takeIf { it.size >= 2 }?.let { PitchGender.registerOf(it[it.size / 2]) }?.let {
                if (it == com.ahcrazy.video2.core.dubbing.GeminiRegister.MASCULINE) "male" else "female"
            }
        }
        return out
    }
}
