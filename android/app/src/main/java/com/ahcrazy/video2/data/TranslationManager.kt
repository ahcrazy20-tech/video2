package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.model.RefinerProvider
import com.ahcrazy.video2.core.model.STTProvider
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.core.model.TranslatorProvider
import com.ahcrazy.video2.core.net.AlignmentException
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.SttClient
import com.ahcrazy.video2.core.net.TranslateClient
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.core.util.SubtitleText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Subtitle pipeline with per-step checkpointing — port of TranslationManager + AudioPipeline:
 * extract audio → STT → AI refine → contextual translate → 3 SRTs (orig / translated / bilingual).
 * Every chunk & batch is written to disk instantly, so a killed app resumes mid-job.
 * Re-translating reuses the saved transcript (never re-runs STT).
 */
class TranslationManager(
    private val ctx: Context, private val library: LibraryStore, private val settings: AppSettings
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val root = File(ctx.filesDir, "Translations").apply { mkdirs() }
    private val jobsFile = File(root, "jobs.json")
    private val chat = ChatClient()
    private val translator = TranslateClient(settings, chat)
    private val stt = SttClient(settings)

    private val active = mutableMapOf<String, Job>()
    private val _jobs = MutableStateFlow<List<TranslationJob>>(emptyList())
    val jobs: StateFlow<List<TranslationJob>> = _jobs
    init { loadJobs() }

    fun start(videoId: String, source: SubLang, target: SubLang,
              sttP: STTProvider, refiner: RefinerProvider, translatorP: TranslatorProvider): TranslationJob {
        val video = library.byId(videoId) ?: throw IllegalStateException("الفيديو مش موجود")
        val job = TranslationJob(UUID.randomUUID().toString(), videoId, video.title,
            source.code, target.code, sttP.id, refiner.id, translatorP.id)
        _jobs.value = listOf(job) + _jobs.value; persistJobs()
        run(job)
        return job
    }

    @Synchronized fun cancel(id: String) {
        active.remove(id)?.cancel()
        patch(id) { it.copy(phase = TranslationPhase.CANCELLED) }
    }

    @Synchronized fun delete(id: String) {
        active.remove(id)?.cancel()
        _jobs.value = _jobs.value.filter { it.id != id }; persistJobs()
    }

    fun resume(id: String) { val j = _jobs.value.firstOrNull { it.id == id } ?: return; run(j) }

    /** Updates a job only while its coroutine is still wanted, so a cancelled run cannot overwrite the status. */
    private fun CoroutineScope.update(id: String, f: (TranslationJob) -> TranslationJob) =
        synchronized(this@TranslationManager) { ensureActive(); patch(id, f) }

    @Synchronized private fun run(job: TranslationJob) {
        if (active[job.id]?.isActive == true) return
        active[job.id] = scope.launch {
            val dir = File(root, job.id).apply { mkdirs() }
            try {
                val video = library.byId(job.videoId) ?: throw IllegalStateException("الفيديو اتحذف")
                update(job.id) { it.copy(message = null) }
                // 1) Transcript reuse or STT
                val transcriptFile = File(dir, "cues-original.json")
                var cues: List<SubCue> = if (transcriptFile.exists()) readCues(transcriptFile) else
                    transcribe(job, File(video.localPath), dir).also { writeCues(transcriptFile, it) }
                // 2) AI refinement (proofreading) — skippable
                val refinedFile = File(dir, "cues-refined.json")
                if (RefinerProvider.of(job.refinerProvider) != RefinerProvider.OFF) {
                    cues = if (refinedFile.exists()) readCues(refinedFile) else {
                        update(job.id) { it.copy(phase = TranslationPhase.REFINING, progress = 0.55, cueCount = cues.size) }
                        refine(cues, job).also { ensureActive(); writeCues(refinedFile, it) }
                    }
                }
                // 3) Contextual batch translation with failover, checkpoint per batch
                update(job.id) { it.copy(phase = TranslationPhase.TRANSLATING, progress = 0.65, cueCount = cues.size) }
                val source = SubLang.of(job.sourceLang)
                val target = SubLang.of(job.targetLang)
                val provider = TranslatorProvider.of(job.translatorProvider)
                val checkpoint = File(dir, "cues-translated-${target.code}.json")
                if (checkpoint.exists()) {
                    val saved = readCues(checkpoint).associateBy { it.index }
                    cues = cues.map { c -> c.copy(translated = saved[c.index]?.translated ?: "") }
                }
                var finished = 0
                for (batch in cues.chunked(30)) {
                    val pending = batch.filter { it.translated.isBlank() }
                    if (pending.isNotEmpty()) {
                        translate(pending, source, target, provider)
                        ensureActive()
                        writeCues(checkpoint, cues)
                    }
                    finished += batch.size
                    update(job.id) { it.copy(progress = 0.65 + 0.3 * finished / cues.size.coerceAtLeast(1)) }
                }
                writeCues(checkpoint, cues)
                // 4) Three SRT outputs registered on the video
                update(job.id) { it.copy(phase = TranslationPhase.SAVING, progress = 0.97) }
                val subDir = File(library.subtitlesDir, video.id).apply { mkdirs() }
                val orig = File(subDir, "orig.srt").apply { writeText(SrtCodec.write(cues, "original")) }
                val tran = File(subDir, "target.srt").apply { writeText(SrtCodec.write(cues, "translated")) }
                val bili = File(subDir, "bilingual.srt").apply { writeText(SrtCodec.write(cues, "bilingual")) }
                // Re-read the video so changes made while the job ran are kept.
                val latest = library.byId(video.id) ?: throw IllegalStateException("الفيديو اتحذف")
                library.update(latest.copy(
                    subtitleFiles = mapOf("orig" to orig.absolutePath, "target" to tran.absolutePath, "bilingual" to bili.absolutePath),
                    subtitleTargetLang = target.code))
                update(job.id) { it.copy(phase = TranslationPhase.DONE, progress = 1.0, cueCount = cues.size, message = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(job.id) { it.copy(phase = TranslationPhase.FAILED, message = e.message ?: "فشلت المهمة") }
            }
        }
    }

    /** Transcribes the audio part by part; every finished part is saved so a retry skips it. */
    private fun CoroutineScope.transcribe(job: TranslationJob, video: File, dir: File): List<SubCue> {
        update(job.id) { it.copy(phase = TranslationPhase.EXTRACTING, progress = 0.05) }
        val audioDir = File(dir, "audio")
        val parts = AudioExtractor.extract(video, audioDir) { ensureActive() }
        val all = mutableListOf<SubCue>()
        parts.forEachIndexed { i, part ->
            update(job.id) { it.copy(phase = TranslationPhase.TRANSCRIBING, progress = 0.1 + 0.4 * i / parts.size,
                message = if (parts.size > 1) "جزء ${i + 1} من ${parts.size}" else null) }
            val saved = File(dir, "stt-part-$i.json")
            val cues = if (saved.exists()) readCues(saved) else
                stt.transcribeGroq(part.file, job.sourceLang).also { ensureActive(); writeCues(saved, it) }
            cues.filter { it.original.isNotBlank() }.forEach { c ->
                all += SubCue(all.size, c.startSec + part.offsetSec, c.endSec + part.offsetSec,
                    original = SubtitleText.oneLine(c.original))
            }
        }
        if (all.isEmpty()) throw IllegalStateException("التفريغ رجع فاضي — راجع المفتاح أو جرّب فيديو تاني")
        audioDir.deleteRecursively()
        update(job.id) { it.copy(message = null) }
        return all
    }

    /** Fills in translations; a reply that does not line up is retried in two smaller halves. */
    private fun CoroutineScope.translate(cues: List<SubCue>, source: SubLang, target: SubLang, provider: TranslatorProvider) {
        ensureActive()
        try {
            val out = translator.translateBatch(cues, source, target, provider)
            cues.forEachIndexed { i, c -> c.translated = out[i] }
        } catch (e: AlignmentException) {
            if (cues.size == 1) throw e
            val half = cues.size / 2
            translate(cues.subList(0, half), source, target, provider)
            translate(cues.subList(half, cues.size), source, target, provider)
        }
    }

    private fun CoroutineScope.refine(cues: List<SubCue>, job: TranslationJob): List<SubCue> {
        val p = RefinerProvider.of(job.refinerProvider)
        val providerId = when (p) {
            RefinerProvider.AUTO -> listOf("gemini", "groq", "cerebras", "sambanova", "nvidia", "cohere", "zai", "openrouter")
                .firstOrNull { settings.hasKey(it) } ?: return cues
            RefinerProvider.OFF -> return cues
            else -> p.id
        }
        val key = settings.getKey(providerId) ?: return cues
        return cues.chunked(30).flatMap { batch ->
            ensureActive()
            runCatching {
                val out = chat.chat(providerId, key,
                    "You proofread speech-to-text subtitles: fix recognition errors and homophones, complete cut-off words, " +
                        "keep the SAME numbering and language, exactly one line per number, no explanations.",
                    SubtitleText.numbered(batch.map { it.original }))
                // An incomplete reply keeps the original lines.
                SubtitleText.parseNumbered(out, batch.size)?.let { lines -> batch.mapIndexed { i, c -> c.copy(original = lines[i]) } } ?: batch
            }.getOrDefault(batch)
        }
    }

    fun cuesFor(jobId: String): List<SubCue> {
        val dir = File(root, jobId)
        val job = _jobs.value.firstOrNull { it.id == jobId }
        val f = File(dir, "cues-translated-${job?.targetLang ?: "ar"}.json")
        val src = if (f.exists()) f else File(dir, "cues-refined.json").takeIf { it.exists() } ?: File(dir, "cues-original.json")
        return if (src.exists()) readCues(src) else emptyList()
    }
    fun saveCues(jobId: String, cues: List<SubCue>) {
        val job = _jobs.value.firstOrNull { it.id == jobId } ?: return
        val dir = File(root, jobId).apply { mkdirs() }
        writeCues(File(dir, "cues-translated-${job.targetLang}.json"), cues)
        // Refresh SRTs so the player sees edits instantly
        val video = library.byId(job.videoId) ?: return
        if (video.subtitleFiles.isNotEmpty()) {
            video.subtitleFiles["orig"]?.let { File(it).writeText(SrtCodec.write(cues, "original")) }
            video.subtitleFiles["target"]?.let { File(it).writeText(SrtCodec.write(cues, "translated")) }
            video.subtitleFiles["bilingual"]?.let { File(it).writeText(SrtCodec.write(cues, "bilingual")) }
        }
    }

    private fun writeCues(f: File, cues: List<SubCue>) {
        val arr = JSONArray()
        cues.forEach { c -> arr.put(JSONObject().put("i", c.index).put("s", c.startSec).put("e", c.endSec).put("o", c.original).put("t", c.translated)) }
        f.writeText(arr.toString())
    }
    private fun readCues(f: File): List<SubCue> {
        val arr = JSONArray(f.readText())
        return (0 until arr.length()).map { val o = arr.getJSONObject(it); SubCue(o.getInt("i"), o.getDouble("s"), o.getDouble("e"), o.getString("o"), o.optString("t")) }
    }

    @Synchronized private fun patch(id: String, f: (TranslationJob) -> TranslationJob) {
        _jobs.value = _jobs.value.map { if (it.id == id) f(it) else it }; persistJobs()
    }
    @Synchronized private fun persistJobs() {
        runCatching {
            val arr = JSONArray()
            _jobs.value.forEach { j -> arr.put(JSONObject().apply {
                put("id", j.id); put("videoId", j.videoId); put("videoTitle", j.videoTitle)
                put("sourceLang", j.sourceLang); put("targetLang", j.targetLang)
                put("stt", j.sttProvider); put("refiner", j.refinerProvider); put("translator", j.translatorProvider)
                put("phase", j.phase.name); put("progress", j.progress); put("cueCount", j.cueCount)
                put("createdAt", j.createdAt); put("message", j.message ?: JSONObject.NULL)
            }) }
            jobsFile.writeText(arr.toString())
        }
    }
    private fun loadJobs() {
        if (!jobsFile.exists()) return
        runCatching {
            val arr = JSONArray(jobsFile.readText())
            _jobs.value = (0 until arr.length()).map { val o = arr.getJSONObject(it)
                TranslationJob(o.getString("id"), o.getString("videoId"), o.getString("videoTitle"),
                    o.optString("sourceLang", "auto"), o.optString("targetLang", "ar"),
                    o.optString("stt", "auto"), o.optString("refiner", "auto"), o.optString("translator", "auto"),
                    runCatching { TranslationPhase.valueOf(o.getString("phase")) }.getOrDefault(TranslationPhase.QUEUED)
                        .let { if (it in setOf(TranslationPhase.DONE, TranslationPhase.FAILED, TranslationPhase.CANCELLED)) it else TranslationPhase.PAUSED },
                    o.optDouble("progress"), o.optInt("cueCount"), if (o.isNull("message")) null else o.optString("message"), o.optLong("createdAt"))
            }
        }
    }
}
