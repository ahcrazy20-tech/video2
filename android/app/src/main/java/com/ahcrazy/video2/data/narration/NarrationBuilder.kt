package com.ahcrazy.video2.data.narration

import android.content.Context
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.MAX_DUB_FRAMES
import com.ahcrazy.video2.core.dubbing.NarrationLine
import com.ahcrazy.video2.core.dubbing.NarrationPlan
import com.ahcrazy.video2.core.dubbing.TimedDubWav
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.GeminiVision
import com.ahcrazy.video2.data.VideoFrames
import com.ahcrazy.video2.data.dubbing.EdgeTtsEngine
import com.ahcrazy.video2.data.dubbing.EdgeVoice
import com.ahcrazy.video2.data.dubbing.resampleLinear
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/** Why the narrator track could not be built, in words the player can show. */
internal class NarrationFailure(message: String) : Exception(message)

/**
 * Builds the narrator track of a video («مسلسل مسموع»): finds the stretches where no caption line is on screen ([NarrationPlan]), sends one
 * still of each to Gemini (text and pictures only: no speech quota is spent), has the free Edge voice read the sentences it gets back
 * and lays them at their time in one wav the length of the video. The track is played next to the video like the separated music.
 */
internal object NarrationBuilder {
    /** The narrator speaks Egyptian Arabic in a calm male voice; the pictures are described in the same dialect. */
    private val VOICE = EdgeVoice("ar-EG-ShakirNeural", 0)
    private const val LANGUAGE = "Egyptian Arabic (colloquial)"
    /** A narrator line may run this long past the end of its quiet stretch before it is cut with a short fade. */
    private const val OVERRUN_SEC = 1.0
    private const val FADE_FRAMES = DUB_SAMPLE_RATE / 8

    /** Reports `done of total` steps and a short word for the stage. Returns how many narrator lines the track has. */
    suspend fun build(app: Video2Application, video: SavedVideo, cues: List<SubCue>, onStep: (done: Int, total: Int, stage: String) -> Unit): Int {
        val context: Context = app
        val ctx = currentCoroutineContext()
        val work = File(context.cacheDir, "narration-work/${video.id.filter { it.isLetterOrDigit() || it == '-' }}").apply { mkdirs() }
        try {
            val file = withContext(Dispatchers.IO) { app.translations.framesSource(video, work) { ctx.ensureActive() } }
            if (!file.isFile) throw NarrationFailure("ما لقيتش ملف الفيديو.")
            val duration = withContext(Dispatchers.IO) { VideoFrames.durationSec(file) }
            if (duration <= 0.0) throw NarrationFailure("ما قدرتش أعرف مدة الفيديو.")
            if (cues.size < 5) throw NarrationFailure("الفيديو محتاج ترجمة الأول عشان أعرف فين الكلام وفين الصمت.")
            val gaps = NarrationPlan.gaps(cues, duration)
            if (gaps.isEmpty()) throw NarrationFailure("مفيش لحظات صامتة طويلة كفاية في الفيديو ده.")
            val router = app.translations.visionRouter()
            if (!router.hasKeys) throw NarrationFailure("محتاج مفتاح Gemini عشان يوصف المشاهد الصامتة.")

            // 1. The stills, then the sentences (a few stills in one request: text and pictures only).
            onStep(0, gaps.size, "بصوّر لحظات الصمت")
            val frames = withContext(Dispatchers.IO) { VideoFrames.sampleAt(file, gaps.map(NarrationPlan::frameTime)) }
            val pairs = gaps.mapNotNull { g -> frames.minByOrNull { abs(it.timeSec - NarrationPlan.frameTime(g)) }?.takeIf { abs(it.timeSec - NarrationPlan.frameTime(g)) < 1.0 }?.let { g to it } }
            if (pairs.isEmpty()) throw NarrationFailure("ما قدرتش أاخد لقطات من الفيديو.")
            val lines = ArrayList<NarrationLine>()
            var answered = 0
            val batches = pairs.chunked(NarrationPlan.FRAMES_PER_REQUEST)
            batches.forEachIndexed { i, batch ->
                ctx.ensureActive()
                onStep(i, batches.size, "بوصف المشاهد")
                val prompt = NarrationPlan.prompt(video.title, LANGUAGE, batch.map { it.first })
                val reply = try { withContext(Dispatchers.IO) { GeminiVision.ask(router, prompt, batch.map { it.second }) } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { DiagLog.log("narration", "describing ${batch.size} stills failed", e); null }
                if (reply != null) answered++
                lines += NarrationPlan.parse(reply, batch.map { it.first })
            }
            if (answered == 0) throw NarrationFailure("Gemini ما ردّش على وصف المشاهد. جرّب بعد شوية.")
            if (lines.isEmpty()) throw NarrationFailure("ما لقيتش مشاهد صامتة فيها حاجة تتوصف.")

            // 2. The voice, one clip per sentence (the free Edge voice), then the clips laid at their time.
            val engine = EdgeTtsEngine(context.cacheDir)
            val clips = ArrayList<Pair<NarrationLine, ShortArray>>()
            lines.forEachIndexed { i, line ->
                ctx.ensureActive()
                onStep(i, lines.size, "بقرأ الوصف")
                val out = File(work, "line-$i.wav")
                try {
                    engine.synthesize(VOICE, line.text, "ar-EG", i + 1, out)
                    val pcm = readSpeechWav(out) { }
                    val samples = if (pcm.rate == DUB_SAMPLE_RATE) pcm.samples else resampleLinear(pcm.samples, pcm.rate, DUB_SAMPLE_RATE)
                    if (samples.isNotEmpty()) clips += line to samples
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { DiagLog.log("narration", "line ${i + 1} could not be read aloud", e) }
                finally { runCatching { out.delete() } }
            }
            if (clips.isEmpty()) throw NarrationFailure("الصوت المجاني ما قدرش يقرا الوصف. جرّب بعد شوية.")
            val track = NarrationStore.wav(context, video.id)
            val tmp = File(track.path + ".tmp")
            val endFrame = (duration * DUB_SAMPLE_RATE).toLong().coerceIn(1L, MAX_DUB_FRAMES)
            withContext(Dispatchers.IO) {
                RandomAccessFile(tmp, "rw").use { raf ->
                    val wav = TimedDubWav(raf, endFrame) { ctx.ensureActive() }
                    clips.sortedBy { it.first.startSec }.forEach { (line, samples) ->
                        val start = (line.startSec * DUB_SAMPLE_RATE).toLong().coerceIn(0L, endFrame - 1)
                        val room = ((line.endSec - line.startSec + OVERRUN_SEC) * DUB_SAMPLE_RATE).toLong().coerceAtLeast(DUB_SAMPLE_RATE.toLong())
                        val count = minOf(samples.size.toLong(), room, endFrame - start).toInt()
                        val part = samples.copyOf(count)
                        // A line that runs past its room ends with a short fade instead of a click.
                        if (count < samples.size) for (k in 0 until minOf(FADE_FRAMES, count)) {
                            val at = count - 1 - k
                            part[at] = (part[at] * (k.toDouble() / FADE_FRAMES)).toInt().toShort()
                        }
                        wav.add(start, part)
                    }
                    wav.finish()
                }
                if (!tmp.renameTo(track)) { track.delete(); if (!tmp.renameTo(track)) throw NarrationFailure("ما قدرتش أحفظ ملف الراوي.") }
                val notes = JSONObject().put("builtAt", System.currentTimeMillis()).put("title", video.title).put("lines", JSONArray(clips.map { (l, _) ->
                    JSONObject().put("start", l.startSec).put("end", l.endSec).put("text", l.text) }))
                NarrationStore.notes(context, video.id).writeText(notes.toString())
            }
            DiagLog.log("narration", "narrator track of ${video.id.take(8)}: ${clips.size} lines in ${gaps.size} quiet stretches")
            return clips.size
        } finally {
            runCatching { work.deleteRecursively() }
        }
    }
}
