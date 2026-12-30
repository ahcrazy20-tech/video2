package com.ahcrazy.video2.data.offline

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.AtomicFile
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.SpeechRun
import com.ahcrazy.video2.core.util.SpeedAdvice
import com.ahcrazy.video2.core.util.TranslateRun
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class SpeedReport(
    val videoTitle: String, val speechModel: String, val clipMs: Long,
    val speech: List<SpeechRun>, val translation: List<TranslateRun>, val gpuSkipped: Boolean, val finishedAt: Long
)

internal data class SpeedState(val report: SpeedReport? = null, val step: String = "", val issue: OfflineIssue? = null,
                               val cancelled: Boolean = false)

/**
 * Times the installed engines on a short stretch of a saved video. It reads the video only,
 * writes to its own cache folder, and changes no job or model.
 */
internal class SpeedTest(private val context: Context, private val models: OfflineModels, private val work: OfflineWork,
                         private val engines: LocalEngines = JniEngines) {
    private companion object {
        const val HEAD_SECONDS = 90
        /** Under Whisper's 30 s window, so every run does the same amount of work. */
        const val CLIP_SECONDS = 28
        val SAMPLE_LINES = listOf(
            "I told you we would meet at the station tonight.",
            "She has been working on this project for three years.",
            "Wait, that is not what I meant at all.",
            "Can you show me how this thing actually works?",
            "The results were far better than anyone expected.",
            "Let's call it a day and start again tomorrow morning.")
    }

    private val prefs by lazy { context.getSharedPreferences("speed-test", Context.MODE_PRIVATE) }
    private val _state by lazy { MutableStateFlow(SpeedState(load())) }
    val state by lazy { _state.asStateFlow() }

    // Survives a process crash inside a GPU driver, so the next test skips the GPU.
    private val gpuMarker get() = File(context.filesDir, "speed-test-vulkan-active")
    val gpuBlocked: Boolean get() = hasCheckpoint(gpuMarker)
    fun allowGpuAgain() { AtomicFile(gpuMarker).delete() }

    fun cancel() = work.cancel(OfflineWorkKind.SPEED_TEST, "speed")

    /** Returns false when another offline task is already running. */
    fun start(video: SavedVideo, speech: OfflineModel): Boolean {
        require(speech in OfflineModel.speechModels && !speech.isMoonshine && !speech.isQwen)
        val translators = listOf(OfflineModel.FIREFOX_EN_AR, OfflineModel.HYMT_LITE)
            .filter { model -> model.requiredBundles.all { models.ready(it) && models.compatible(it) } }
        val previous = _state.value.report
        val accepted = work.submit(OfflineWorkKind.SPEED_TEST, "speed", onFinish = { error ->
            if (error != null) _state.value = SpeedState(previous,
                issue = if (OfflineWork.cancelled(error)) null else (error as? OfflineFailure)?.issue
                    ?: if (error is OutOfMemoryError) OfflineIssue.MEMORY else OfflineIssue.TRANSCRIPTION,
                cancelled = OfflineWork.cancelled(error))
        }) { signal, notify -> execute(video, speech, translators, signal, notify) }
        return accepted
    }

    private fun execute(video: SavedVideo, speech: OfflineModel, translators: List<OfflineModel>, signal: CancellationSignal,
                    notify: (Double) -> Unit) {
        val previous = _state.value.report
        fun step(name: String, progress: Double) {
            signal.throwIfCanceled()
            _state.value = SpeedState(previous, step = name)
            notify(progress)
        }
        val input = File(video.localPath)
        if (video.kind == MediaKind.HLS || video.kind == MediaKind.DASH || input.extension.lowercase() in setOf("m3u8", "mpd") ||
            !input.isFile) throw OfflineFailure(OfflineIssue.AUDIO)
        models.path(speech) // fail early when it is missing or memory is too low
        step("audio", 0.02)
        val clip = clip(input, signal)
        val runs = mutableListOf<SpeechRun>()
        var gpuSkipped = false
        val configurations = buildList {
            for (gpu in listOf(false, true)) {
                add(gpu to false)
                if (speech.supportsFastSpeech) add(gpu to true)
            }
        }
        var done = 0
        for (gpu in listOf(false, true)) {
            if (gpu && (!models.supportsVulkan() || gpuBlocked || !models.canUseVulkan(speech))) { gpuSkipped = true; continue }
            if (gpu) atomicText(gpuMarker, "vulkan")
            var engine: LocalSpeech? = null
            var loadMs = 0L
            try {
                val modes = configurations.filter { it.first == gpu }.map { it.second }
                for (fast in modes) {
                    step("speech:${if (gpu) "gpu" else "cpu"}:${if (fast) "fast" else "accurate"}",
                        0.1 + 0.6 * done++ / configurations.size)
                    runs += try {
                        val active = engine ?: run {
                            val began = SystemClock.elapsedRealtime()
                            val path = models.path(speech)
                            (if (gpu) engines.speechVulkan(path, signal) else engines.speech(path, signal)).also {
                                engine = it
                                loadMs = SystemClock.elapsedRealtime() - began
                            }
                        }
                        if (gpu && !active.vulkan) error("GPU backend did not initialize")
                        val began = SystemClock.elapsedRealtime()
                        val result = active.decode(clip, "auto", "", fast) {}
                        signal.throwIfCanceled()
                        SpeechRun(speech.id, gpu, fast, loadMs, SystemClock.elapsedRealtime() - began,
                            result.segments.joinToString(" ") { it.text.trim() }.take(400))
                    } catch (e: Exception) {
                        signal.throwIfCanceled()
                        SpeechRun(speech.id, gpu, fast, loadMs, null)
                    } catch (e: LinkageError) {
                        SpeechRun(speech.id, gpu, fast, loadMs, null)
                    }
                }
            } finally {
                engine?.close()
                // Reached only if the process survived the GPU run.
                if (gpu) AtomicFile(gpuMarker).delete()
            }
        }
        val translated = translators.mapIndexed { i, model ->
            step("translate:${model.id}", 0.72 + 0.27 * i / translators.size)
            translate(model, signal)
        }
        signal.throwIfCanceled()
        val report = SpeedReport(video.title, speech.id, CLIP_SECONDS.toLong().coerceAtMost(clip.size.toLong() / SAMPLE_RATE) * 1000,
            runs, translated, gpuSkipped, System.currentTimeMillis())
        save(report)
        _state.value = SpeedState(report)
    }

    private fun clip(input: File, signal: CancellationSignal): ShortArray {
        val dir = File(context.cacheDir, "speed-test").apply { mkdirs() }
        val pcm = File(dir, "head.pcm")
        try {
            decodeLocalPcmBounded(input, pcm, MAX_LOCAL_SECONDS, signal::throwIfCanceled, headSeconds = HEAD_SECONDS)
            // The decoder stops just after the head; read no more than that.
            val bytes = ByteArray(minOf(pcm.length(), HEAD_SECONDS * SAMPLE_RATE * 2L).toInt() / 2 * 2)
            pcm.inputStream().use { java.io.DataInputStream(it).readFully(bytes) }
            val all = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(all)
            val size = minOf(all.size, CLIP_SECONDS * SAMPLE_RATE)
            val start = SpeedAdvice.loudestStart(all, size.coerceAtLeast(1))
            val clip = all.copyOfRange(start, start + size)
            if (size < 5 * SAMPLE_RATE || clip.all { it == 0.toShort() }) throw OfflineFailure(OfflineIssue.AUDIO)
            return clip
        } finally { pcm.delete() }
    }

    private fun translate(model: OfflineModel, signal: CancellationSignal): TranslateRun {
        var loadMs = 0L
        return try {
            val began = SystemClock.elapsedRealtime()
            engines.translator(models.path(model), model, signal).use { engine ->
                loadMs = SystemClock.elapsedRealtime() - began
                val start = SystemClock.elapsedRealtime()
                if (model.isFirefox) {
                    models.checkTranslationMemory()
                    if (engine.translateBatch(SAMPLE_LINES).size != SAMPLE_LINES.size) throw OfflineFailure(OfflineIssue.TRANSLATION)
                } else translateLines(SAMPLE_LINES, "Arabic", 51) { prompt, seed ->
                    signal.throwIfCanceled()
                    models.checkTranslationMemory()
                    engine.translate(prompt, seed)
                }
                signal.throwIfCanceled()
                TranslateRun(model.id, SAMPLE_LINES.size, loadMs, SystemClock.elapsedRealtime() - start)
            }
        } catch (e: Exception) {
            signal.throwIfCanceled()
            TranslateRun(model.id, SAMPLE_LINES.size, loadMs, null)
        } catch (e: LinkageError) {
            TranslateRun(model.id, SAMPLE_LINES.size, loadMs, null)
        }
    }

    private fun save(r: SpeedReport) {
        val json = JSONObject().put("video", r.videoTitle).put("model", r.speechModel).put("clipMs", r.clipMs)
            .put("gpuSkipped", r.gpuSkipped).put("at", r.finishedAt)
            .put("speech", JSONArray(r.speech.map {
                JSONObject().put("model", it.model).put("gpu", it.gpu).put("fast", it.fast).put("load", it.loadMs)
                    .put("run", it.runMs ?: -1).put("text", it.text)
            }))
            .put("translation", JSONArray(r.translation.map {
                JSONObject().put("model", it.model).put("lines", it.lines).put("load", it.loadMs).put("run", it.runMs ?: -1)
            }))
        prefs.edit().putString("report", json.toString()).apply()
    }

    private fun load(): SpeedReport? = runCatching {
        val o = JSONObject(prefs.getString("report", null) ?: return null)
        fun <T> list(key: String, map: (JSONObject) -> T) = o.getJSONArray(key).let { a -> (0 until a.length()).map { map(a.getJSONObject(it)) } }
        SpeedReport(o.getString("video"), o.getString("model"), o.getLong("clipMs"),
            list("speech") { SpeechRun(it.getString("model"), it.getBoolean("gpu"), it.getBoolean("fast"), it.getLong("load"),
                it.getLong("run").takeIf { ms -> ms >= 0 }, it.optString("text")) },
            list("translation") { TranslateRun(it.getString("model"), it.getInt("lines"), it.getLong("load"),
                it.getLong("run").takeIf { ms -> ms >= 0 }) },
            o.getBoolean("gpuSkipped"), o.getLong("at"))
    }.getOrNull()
}
