package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.media.AudioChoice
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.OfflinePreset
import com.ahcrazy.video2.core.model.RefinerProvider
import com.ahcrazy.video2.core.model.STTProvider
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.core.model.TranslationMode
import com.ahcrazy.video2.core.model.TranslatorProvider
import com.ahcrazy.video2.core.net.AlignmentException
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.GeminiRefusal
import com.ahcrazy.video2.core.net.GeminiThinking
import com.ahcrazy.video2.core.net.ModelFamily
import com.ahcrazy.video2.core.net.ProviderAnswer
import com.ahcrazy.video2.core.net.ProviderProfiles
import com.ahcrazy.video2.core.net.TextRouting
import com.ahcrazy.video2.core.net.TextStage
import com.ahcrazy.video2.core.net.TextTrace
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.core.net.ModelUsage
import com.ahcrazy.video2.core.net.SttClient
import com.ahcrazy.video2.core.net.TranslateClient
import com.ahcrazy.video2.core.util.ArabicStyle
import com.ahcrazy.video2.core.util.CloudSpeed
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.core.util.SubtitleText
import com.ahcrazy.video2.core.util.TranslationContext
import com.ahcrazy.video2.core.util.TranslationPrompts
import com.ahcrazy.video2.core.util.TranscriptCleaner
import com.ahcrazy.video2.core.util.TranscriptConsensus
import com.ahcrazy.video2.core.util.TranslationRepair
import com.ahcrazy.video2.core.util.TranslationReview
import com.ahcrazy.video2.data.GeminiTranslateEvent
import com.ahcrazy.video2.data.GeminiTranslateRouter
import com.ahcrazy.video2.data.offline.CueJson
import com.ahcrazy.video2.data.offline.OfflineFailure
import com.ahcrazy.video2.data.offline.OfflineIssue
import com.ahcrazy.video2.data.offline.OfflineModel
import com.ahcrazy.video2.data.offline.OfflineModels
import com.ahcrazy.video2.data.offline.OfflinePipeline
import com.ahcrazy.video2.data.offline.OfflineStats
import com.ahcrazy.video2.data.offline.OfflineWork
import com.ahcrazy.video2.data.offline.OfflineWorkKind
import com.ahcrazy.video2.data.offline.RETIRED_TRANSLATOR_ID
import com.ahcrazy.video2.data.offline.atomicText
import com.ahcrazy.video2.data.offline.detectedSourceCode
import com.ahcrazy.video2.data.offline.hasCheckpoint
import com.ahcrazy.video2.data.offline.hymtSourceLanguages
import com.ahcrazy.video2.data.offline.readCheckpoint
import com.ahcrazy.video2.data.offline.readOfflinePerformance
import com.ahcrazy.video2.data.offline.supportsLocalPair
import com.ahcrazy.video2.data.offline.supportsSilenceGate
import com.ahcrazy.video2.data.offline.toJson
import com.ahcrazy.video2.core.util.TranscriptGaps
import com.ahcrazy.video2.core.util.ChunkSeams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import com.ahcrazy.video2.core.util.Glossary

internal data class SavedSourcePreview(val detectedCode: String?, val sample: List<String>)

/** Library subtitle jobs, with a persisted, no-fallback split between local and cloud inference. */
class TranslationManager internal constructor(
    ctx: Context, private val library: LibraryStore, private val settings: AppSettings,
    private val offlineModels: OfflineModels, private val offlineWork: OfflineWork
) {
    private val appContext = ctx.applicationContext
    private companion object {
        const val MAX_AUTO_RESUMES = 3
        val RESUMABLE = setOf(TranslationPhase.PAUSED, TranslationPhase.FAILED, TranslationPhase.CANCELLED)
        val ACTIVE = TranslationPhase.entries.toSet() - RESUMABLE - TranslationPhase.DONE
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val root = File(ctx.filesDir, "Translations").apply { mkdirs() }
    private val learnedEdits = com.ahcrazy.video2.core.util.LearnedEditsStore(File(root, "learned-edits.txt"))

    /** Called when the user saved subtitle edits: a small word-choice fix on exactly one line is remembered for later videos. */
    fun learnFromEdit(before: List<SubCue>, after: List<SubCue>) {
        if (before.size != after.size) return
        val changed = before.indices.filter { before[it].translated != after[it].translated }
        if (changed.size != 1) return
        val i = changed.single()
        com.ahcrazy.video2.core.util.LearnedEdits.diff(before[i].translated, after[i].translated)?.let(learnedEdits::learn)
    }
    private val jobsFile = File(root, "jobs.json")
    private val chat by lazy { ChatClient() }
    private val translator by lazy { TranslateClient(settings, chat, com.ahcrazy.video2.core.net.TranslationCache(File(appContext.cacheDir, "translation-cache"))) }
    private val stt by lazy { SttClient(settings) }
    private val offline = OfflinePipeline(offlineModels::path, checkTranslationMemory = offlineModels::checkTranslationMemory,
        vulkanSupported = offlineModels::supportsVulkan, vulkanHeadroom = offlineModels::canUseVulkan,
        overlapSupported = offlineModels::supportsOverlap, overlapHeadroom = offlineModels::overlapHasHeadroom)
    private val cloudWorkers = mutableMapOf<String, Job>()

    private val choices = ctx.getSharedPreferences("translate-choices", Context.MODE_PRIVATE)
    private val geminiHealth = ctx.getSharedPreferences(GeminiKeyPool.HEALTH_PREFS, Context.MODE_PRIVATE)
    /** The user's names and terms, used by every cloud translation. */
    var glossaryText: String
        get() = choices.getString("glossary", "").orEmpty()
        set(value) { choices.edit().putString("glossary", value).apply() }

    private val _jobs = MutableStateFlow<List<TranslationJob>>(emptyList())
    val jobs: StateFlow<List<TranslationJob>> = _jobs
    /** Cloud jobs that were running when the process died (swipe-away, OS kill, crash). */
    private val interruptedCloudIds = mutableListOf<String>()


    /**
     * A long cloud job must not wait for the user to notice it stopped. Jobs whose process was killed mid-run
     * start again by themselves from their checkpoints, at most three times in a row so a crash loop can't spin.
     */
    private fun resumeInterruptedCloud() {
        val ids = interruptedCloudIds.toList().also { interruptedCloudIds.clear() }
        for (id in ids) scheduleRecovery(id)
    }

    // A stalled progress bar is not evidence of a dead worker. Never overlap two runs.
    @Synchronized private fun scheduleRecovery(id: String) {
        if (_jobs.value.none { it.id == id && it.phase == TranslationPhase.PAUSED }) return
        val tries = choices.getInt("autoresume-$id", 0)
        if (tries >= MAX_AUTO_RESUMES) {
            patch(id) { it.copy(message = "توقفت الاستعادة بعد ٣ محاولات، راجع المهمة قبل الاستئناف") }
            return
        }
        patch(id) { it.copy(phase = TranslationPhase.QUEUED, message = "استعادة من آخر حفظ · محاولة ${tries + 1}/$MAX_AUTO_RESUMES") }
        val queued = _jobs.value.first { it.id == id }
        scope.launch {
            delay(2_000)
            synchronized(this@TranslationManager) {
                if (cloudWorkers.containsKey(id) || _jobs.value.none { it === queued }) return@synchronized
                choices.edit().putInt("autoresume-$id", tries + 1).apply()
                startCloud(queued)
            }
        }
    }

    @Synchronized internal fun start(videoId: String, source: SubLang, target: SubLang,
              sttP: STTProvider, refiner: RefinerProvider, translatorP: TranslatorProvider,
              style: ArabicStyle = ArabicStyle.MSA, localSpeech: OfflineModel? = null, localFast: Boolean = false,
              localPreset: OfflinePreset = OfflinePreset.CPU): TranslationJob {
        val video = library.byId(videoId) ?: throw IllegalStateException("الفيديو مش موجود")
        val local = sttP == STTProvider.LOCAL && localSpeech != null
        val job = TranslationJob(UUID.randomUUID().toString(), videoId, video.title,
            source.code, target.code, sttP.id, refiner.id, translatorP.id, arabicStyle = style.id,
            offlineSpeechModel = localSpeech?.id.takeIf { local }, offlineFastSpeech = local && localFast && localSpeech!!.supportsFastSpeech,
            offlinePreset = if (local) localPreset else OfflinePreset.CPU)
        add(job)
        startCloud(job)
        return job
    }

    @Synchronized internal fun startOffline(videoId: String, source: SubLang, target: SubLang, speech: OfflineModel, model: OfflineModel,
                                             fastSpeech: Boolean = false, preset: OfflinePreset = OfflinePreset.CPU,
                                             silenceGate: Boolean = false): Boolean {
        if (offlineWork.status.value != null || speech !in OfflineModel.speechModels || model !in OfflineModel.translators || target == SubLang.AUTO ||
            !supportsLocalPair(source.code, target.code, speech, model) || (silenceGate && !supportsSilenceGate(source.code, speech)) ||
            (speech.isMoonshine && offlineModels.moonshineIssue != null)) return false
        val video = library.byId(videoId) ?: return false
        val job = TranslationJob(UUID.randomUUID().toString(), videoId, video.title, source.code, target.code,
            mode = TranslationMode.ON_DEVICE, offlineModel = model.id, offlineSpeechModel = speech.id,
            offlineFastSpeech = fastSpeech && speech.supportsFastSpeech, offlinePreset = if (speech.isMoonshine) OfflinePreset.CPU else preset,
            offlineSilenceGate = silenceGate)
        add(job)
        startOffline(job)
        return true
    }

    private fun savedTranscript(job: TranslationJob): File? {
        if (runCatching { UUID.fromString(job.id).toString() }.getOrNull() != job.id) return null
        val dir = File(root, job.id)
        return dir.takeIf { listOf("cues-original.json", "offline-language.txt", "offline-source.json")
            .all { name -> hasCheckpoint(File(dir, name)) } }
    }

    /** Don't suggest a new transcript when the existing job can just finish translating. */
    internal fun moonshineRetryIssue(job: TranslationJob): OfflineIssue? {
        if (job.mode != TranslationMode.ON_DEVICE || job.phase !in RESUMABLE || job.offlineSpeechModel != OfflineModel.MOONSHINE_EN.id ||
            job.offlineTranscriptFrom != null || hasCheckpoint(File(File(root, job.id), "cues-original.json"))) return null
        return offlineModels.moonshineIssue
    }

    internal fun canCorrectSource(job: TranslationJob): Boolean = job.mode == TranslationMode.ON_DEVICE &&
        job.phase == TranslationPhase.FAILED && job.offlineIssue == OfflineIssue.LANGUAGE.name &&
        OfflineModel.translatorForJob(job.offlineModel) != null && OfflineModel.speechForJob(job.offlineSpeechModel) != null &&
        savedTranscript(job) != null

    internal suspend fun savedSourcePreview(job: TranslationJob): SavedSourcePreview? = withContext(Dispatchers.IO) {
        if (!canCorrectSource(job)) return@withContext null
        val dir = savedTranscript(job) ?: return@withContext null
        runCatching {
            val code = detectedSourceCode(readCheckpoint(File(dir, "offline-language.txt")))
            val sample = CueJson.read(File(dir, "cues-original.json")).asSequence().map { it.original.trim() }
                .filter { it.isNotEmpty() }.take(3).map { it.take(240) }.toList()
            SavedSourcePreview(code, sample).takeIf { sample.isNotEmpty() }
        }.getOrNull()
    }

    /** Keep the original job and use its transcript in a separate, explicitly corrected job. */
    @Synchronized internal fun translateWithCorrectedSource(id: String, source: SubLang): Boolean {
        if (source.code !in hymtSourceLanguages || offlineWork.status.value != null) return false
        val previous = _jobs.value.firstOrNull { it.id == id && canCorrectSource(it) } ?: return false
        val model = OfflineModel.translatorForJob(previous.offlineModel) ?: return false
        if (source.code != previous.targetLang && !model.requiredBundles.all(offlineModels::ready)) return false
        return startFromTranscript(previous, model, source.code)
    }

    internal fun alternateTranslator(job: TranslationJob): OfflineModel? {
        if (job.mode != TranslationMode.ON_DEVICE || job.phase in ACTIVE || job.offlineIssue in setOf(OfflineIssue.LANGUAGE.name, OfflineIssue.FAST_PAIR.name) ||
            OfflineModel.speechForJob(job.offlineSpeechModel) == null || savedTranscript(job) == null) return null
        return (if (job.offlineModel == OfflineModel.HYMT_LITE.id) OfflineModel.HYMT_Q4 else OfflineModel.HYMT_LITE)
            .takeIf(offlineModels::compatible)
    }

    @Synchronized internal fun retranslate(id: String): Boolean {
        if (offlineWork.status.value != null) return false
        val previous = _jobs.value.firstOrNull { it.id == id } ?: return false
        val model = alternateTranslator(previous)?.takeIf(offlineModels::ready) ?: return false
        return startFromTranscript(previous, model, previous.sourceLang)
    }

    internal fun firefoxTranslator(job: TranslationJob): OfflineModel? {
        if (job.mode != TranslationMode.ON_DEVICE || job.phase in ACTIVE || job.offlineIssue == OfflineIssue.LANGUAGE.name) return null
        val route = OfflineModel.firefoxFor(job.sourceLang, job.targetLang) ?: return null
        val speech = OfflineModel.speechForJob(job.offlineSpeechModel) ?: return null
        return route.takeIf {
            job.offlineModel != it.id && supportsLocalPair(job.sourceLang, job.targetLang, speech, it) &&
                it.requiredBundles.all(offlineModels::compatible) && savedTranscript(job) != null
        }
    }

    @Synchronized internal fun translateSavedWithFirefox(id: String): Boolean {
        if (offlineWork.status.value != null) return false
        val previous = _jobs.value.firstOrNull { it.id == id } ?: return false
        val model = firefoxTranslator(previous)?.takeIf { it.requiredBundles.all(offlineModels::ready) } ?: return false
        return startFromTranscript(previous, model, previous.sourceLang)
    }

    private fun startFromTranscript(previous: TranslationJob, model: OfflineModel, source: String): Boolean {
        val speech = OfflineModel.speechForJob(previous.offlineSpeechModel) ?: return false
        if (!supportsLocalPair(source, previous.targetLang, speech, model)) return false
        val job = previous.copy(id = UUID.randomUUID().toString(), phase = TranslationPhase.QUEUED,
            sourceLang = source, progress = 0.0, cueCount = 0, message = null, createdAt = System.currentTimeMillis(), offlineIssue = null,
            offlineModel = model.id, offlineTranscriptFrom = previous.id, offlinePreset = OfflinePreset.CPU, offlinePerformance = null,
            offlineSilenceGate = false)
        add(job)
        startOffline(job)
        return true
    }

    private fun add(job: TranslationJob) {
        _jobs.value = listOf(job) + _jobs.value
        persistJobs()
    }

    @Synchronized fun cancel(id: String) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        if (job.phase !in ACTIVE) return
        if (job.mode == TranslationMode.ON_DEVICE) offlineWork.cancel(OfflineWorkKind.SUBTITLES, id)
        else {
            patch(id) { it.copy(phase = TranslationPhase.CANCELLED, message = null) }
            cloudWorkers[id]?.cancel()
        }
    }

    @Synchronized fun delete(id: String) {
        if (offlineWork.status.value?.let { it.kind == OfflineWorkKind.SUBTITLES && it.key == id } == true || cloudWorkers.containsKey(id)) return
        _jobs.value = _jobs.value.filterNot { it.id == id }
        persistJobs()
        // Exported SRTs stay available on the video. Remove intermediate PCM/checkpoints.
        File(root, id).deleteRecursively()
    }

    /** Gemini ran out and the user chose to go on with Groq/other keyed providers now instead of waiting. */
    @Synchronized fun resumeWithFallback(id: String) {
        choices.edit().putBoolean("fallback-$id", true).remove("leave-refused-$id").apply()
        resume(id)
    }

    /** Resume and wait for Gemini only. */
    @Synchronized fun resumeWaitingForGemini(id: String) {
        choices.edit().putBoolean("fallback-$id", false).remove("leave-refused-$id").apply()
        resume(id)
    }

    /** Google's content filter refused some lines and the user chose to finish without them: they stay in their own language. */
    @Synchronized fun finishWithoutRefused(id: String) {
        choices.edit().putBoolean("leave-refused-$id", true).apply()
        resume(id)
    }

    @Synchronized fun resume(id: String) {
        val job = _jobs.value.firstOrNull { it.id == id && it.phase in RESUMABLE } ?: return
        moonshineRetryIssue(job)?.let { failOffline(id, it); return }
        // Stopped a moment ago: the old worker may still be unwinding (blocked in a request or a wait). Starting now would be
        // ignored silently, so wait for it to finish, then start again from the checkpoint.
        val old = cloudWorkers[id]
        if (job.mode == TranslationMode.CLOUD && old != null) {
            patch(id, progressOnly = true) { it.copy(message = "بيوقف الشغل السابق وبعدها هيكمل…") }
            val pending = _jobs.value.first { it.id == id }
            scope.launch {
                old.join()
                synchronized(this@TranslationManager) {
                    if (_jobs.value.any { it === pending } && !cloudWorkers.containsKey(id)) resume(id)
                }
            }
            return
        }
        when (job.mode) {
            TranslationMode.ON_DEVICE -> if (job.offlineIssue !in setOf(OfflineIssue.LANGUAGE.name, OfflineIssue.FAST_PAIR.name)) startOffline(job) else Unit
            TranslationMode.CLOUD -> startCloud(job)
        }
    }

    private fun startOffline(job: TranslationJob) {
        if (offlineWork.status.value != null) return
        if (job.offlineModel == RETIRED_TRANSLATOR_ID) {
            failOffline(job.id, OfflineIssue.RETIRED_TRANSLATOR)
            return
        }
        val speech = OfflineModel.speechForJob(job.offlineSpeechModel)
        val target = SubLang.of(job.targetLang)
        val model = OfflineModel.translatorForJob(job.offlineModel)
        if (model == null || speech == null || target == SubLang.AUTO || (job.offlineFastSpeech && !speech.supportsFastSpeech) ||
            (job.offlineSilenceGate && !supportsSilenceGate(job.sourceLang, speech))) {
            failOffline(job.id, OfflineIssue.NOT_SUPPORTED)
            return
        }
        if (!supportsLocalPair(job.sourceLang, job.targetLang, speech, model)) {
            failOffline(job.id, OfflineIssue.FAST_PAIR)
            return
        }
        var savedProgress = job.progress
        var savedCount = job.cueCount
        patch(job.id) { it.copy(phase = TranslationPhase.PREPARING, offlineIssue = null, message = null) }
        try {
            offlineWork.submit(OfflineWorkKind.SUBTITLES, job.id, onFinish = { error ->
                if (error != null) patch(job.id) {
                    val issue = when {
                        OfflineWork.cancelled(error) -> null
                        error is OfflineFailure -> error.issue
                        error is OutOfMemoryError -> OfflineIssue.MEMORY
                        else -> OfflineIssue.SAVE
                    }
                    val phase = when (issue) {
                        null -> TranslationPhase.CANCELLED
                        OfflineIssue.MEMORY, OfflineIssue.LARGE_MODEL_MEMORY, OfflineIssue.TRANSLATOR_MEMORY -> TranslationPhase.PAUSED
                        else -> TranslationPhase.FAILED
                    }
                    it.copy(phase = phase, offlineIssue = issue?.name, progress = savedProgress, cueCount = savedCount)
                }
            }) { signal, notify ->
                val stats = OfflineStats().apply { resumed = job.phase != TranslationPhase.QUEUED && job.progress > 0 }
                val dir = File(root, job.id).apply { mkdirs() }
                val video = library.byId(job.videoId) ?: throw OfflineFailure(OfflineIssue.VIDEO)
                val saved = File(video.localPath)
                if (video.kind == MediaKind.DASH || saved.extension.lowercase() == "mpd") throw OfflineFailure(OfflineIssue.AUDIO)
                // A downloaded HLS folder is joined into one audio file first (kept in the job folder so a resume sees the same file).
                val input = if (!HlsAudioJoin.isPlaylist(saved)) saved else {
                    patch(job.id) { it.copy(phase = TranslationPhase.EXTRACTING, message = "بجهّز صوت قائمة HLS…") }
                    try { HlsAudioJoin.resolve(saved, dir) { signal.throwIfCanceled() } }
                    catch (e: OfflineFailure) { throw e }
                    catch (e: android.os.OperationCanceledException) { throw e }
                    catch (e: Exception) {
                        DiagLog.log("offline", "hls join failed", e)
                        throw OfflineFailure(OfflineIssue.AUDIO)
                    }.also { patch(job.id) { j -> j.copy(message = null) } }
                }
                val source = SubLang.of(job.sourceLang)
                val original = File(dir, "cues-original.json")
                val prior = job.offlineTranscriptFrom
                if (prior != null && !hasCheckpoint(original)) {
                    if (runCatching { UUID.fromString(prior).toString() }.getOrNull() != prior) throw OfflineFailure(OfflineIssue.NO_TRANSCRIPT)
                    val donor = _jobs.value.firstOrNull { it.id == prior && it.videoId == job.videoId && it.mode == TranslationMode.ON_DEVICE }
                        ?: throw OfflineFailure(OfflineIssue.NO_TRANSCRIPT)
                    val explicitSource = source.takeUnless { it == SubLang.AUTO }
                    val corrected = donor.offlineIssue == OfflineIssue.LANGUAGE.name && donor.phase == TranslationPhase.FAILED
                    offline.reuseTranscript(File(root, prior), dir, input, signal,
                        correctedSource = explicitSource.takeIf { corrected }, expectedSource = explicitSource.takeUnless { corrected })
                }
                // Preflight fresh jobs only. Resumes require just the runtime for unfinished work.
                if (!hasCheckpoint(original) && !File(dir, "audio-16k.pcm").isFile &&
                    (!offlineModels.ready(speech) || (source != target && !model.requiredBundles.all(offlineModels::ready)))) {
                    throw OfflineFailure(OfflineIssue.MISSING_MODELS)
                }
                val cues = offline.run(dir, input, source, target, speech, signal, job.offlineFastSpeech, model, job.offlinePreset, stats,
                    silenceGate = job.offlineSilenceGate) { phase, progress, count, checkpoint ->
                    if (checkpoint) { savedProgress = progress; savedCount = count }
                    // Persist the committed boundary, not partial progress from a running decoder.
                    patch(job.id, progressOnly = !checkpoint) { it.copy(phase = phase, progress = progress, cueCount = count) }
                    notify(progress)
                }
                signal.throwIfCanceled()
                patch(job.id) { it.copy(phase = TranslationPhase.SAVING, progress = 0.97) }
                stats.measure(OfflineStats.Stage.EXPORT) {
                    CueJson.write(OfflinePipeline.translatedCuesFile(dir, target.code, model), cues)
                    signal.throwIfCanceled()
                    exportSubtitles(job, video.localPath, cues, target)
                }
                val report = stats.report()
                patch(job.id) { it.copy(phase = TranslationPhase.DONE, progress = 1.0, cueCount = cues.size, offlinePerformance = report) }
                OfflinePipeline.translationCheckpoint(dir, target, model).deleteRecursively()
            }
        } catch (e: OfflineFailure) { failOffline(job.id, e.issue) }
    }

    private fun failOffline(id: String, issue: OfflineIssue) = patch(id) {
        it.copy(phase = TranslationPhase.FAILED, offlineIssue = issue.name, message = null)
    }

    private fun startCloud(job: TranslationJob) {
        check(job.mode == TranslationMode.CLOUD)
        if (cloudWorkers.containsKey(job.id)) return
        patch(job.id) { it.copy(phase = TranslationPhase.PREPARING, message = null) }
        val keepKey = "translate:${job.id}"
        KeepAlive.acquire(appContext, keepKey, "جارٍ ترجمة الترجمات في الخلفية")
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            val dir = File(root, job.id).apply { mkdirs() }
            // Lines Google's content filter refused and no other provider translated, in this run.
            val refusedLines = AtomicInteger()
            try {
                val video = library.byId(job.videoId) ?: throw IllegalStateException("الفيديو اتحذف")
                // 1) Transcript reuse or STT
                var cues: List<SubCue>
                val transcriptFile = File(dir, "cues-original.json")
                if (transcriptFile.exists()) {
                    cues = CueJson.read(transcriptFile)
                    patch(job.id) { it.copy(phase = TranslationPhase.REFINING, progress = 0.45, cueCount = cues.size) }
                } else {
                    // Subtitles stored inside the film (a full dialogue track in the video's language) are a better transcript than
                    // any speech model; only the automatic engine uses them, a provider the user picked is always asked.
                    val embedded = embeddedTranscript(job, video)
                    cues = embedded?.cues ?: if (STTProvider.of(job.sttProvider) == STTProvider.LOCAL) transcribeLocal(job, File(video.localPath), dir)
                    else transcribeCloud(job, File(video.localPath), dir)
                    ensureActive()
                    // Text a speech model invented over silence or music is taken out before anything is translated or dubbed.
                    if (embedded == null) cues = cleanTranscript(cues)
                    CueJson.write(transcriptFile, cues)
                    if (embedded != null) File(dir, "embedded-source.txt").writeText(embedded.language)
                    File(dir, "audio").deleteRecursively()
                }
                // Optional: emotion per line from the sound (SenseVoice), only with a SiliconFlow key. Never fails the job.
                val emotionMark = File(dir, "emotion.done")
                if (!emotionMark.exists() && settings.hasKey(EmotionTagger.KEY_ID)) {
                    patch(job.id, progressOnly = true) { it.copy(message = "بحلّل نبرة المشاعر من الصوت") }
                    val tagged = runCatching {
                        EmotionTagger.annotate(HlsAudioJoin.resolve(File(video.localPath), dir) { }, cues, settings.getKeys(EmotionTagger.KEY_ID), appContext.cacheDir) { done, total ->
                            patch(job.id, progressOnly = true) { it.copy(message = "بحلّل نبرة المشاعر ($done/$total)") }
                        }
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                    if (tagged != null) {
                        cues = tagged.cues
                        if (tagged.tagged > 0) CueJson.write(transcriptFile, cues)
                        if (tagged.completed) emotionMark.writeText("1")
                    }
                }
                // 2) AI refinement (proofreading) — skippable
                val refinedFile = File(dir, "cues-refined.json")
                if (RefinerProvider.of(job.refinerProvider) != RefinerProvider.OFF && !File(dir, "embedded-source.txt").exists()) {
                    // A resumed job must continue from the proofread text, not the raw transcript.
                    cues = if (refinedFile.exists()) CueJson.read(refinedFile) else {
                        patch(job.id) { it.copy(phase = TranslationPhase.REFINING, progress = 0.55, cueCount = cues.size) }
                        refine(cues, job).also { ensureActive(); CueJson.write(refinedFile, it) }
                    }
                }
                // 3) Contextual batch translation with failover, a few batches at a time, checkpoint per batch
                patch(job.id) { it.copy(phase = TranslationPhase.TRANSLATING, progress = 0.65, cueCount = cues.size) }
                val target = SubLang.of(job.targetLang)
                val checkpoint = File(dir, "cues-translated-${target.code}.json")
                val done = ConcurrentHashMap<Int, SubCue>()
                if (hasCheckpoint(checkpoint)) CueJson.read(checkpoint).filter { it.translated.isNotBlank() }
                    .forEach { done[it.index] = it }
                val parts = TranslationParts(checkpoint)
                parts.restore(cues, done)
                fun snapshot() = cues.map { done[it.index] ?: it }
                val usage = ModelUsage()
                val batchLines = TranslationPrompts.batchLines(job.translatorProvider.let { it == "auto" || it == "gemini" } && settings.hasKey("gemini"))
                val batches = cues.indices.chunked(batchLines).filter { range -> range.any { !done.containsKey(cues[it].index) } }
                val leaveRefused = choices.getBoolean("leave-refused-${job.id}", false)
                if (batches.isNotEmpty()) {
                    val base = TranslationContext(title = job.videoTitle,
                        notes = translationNotes(job, cues, target, File(dir, "notes-${target.code}.txt"), sceneBrief(job, video, dir)),
                        style = if (target == SubLang.AR) ArabicStyle.of(job.arabicStyle).instruction else "",
                        glossary = Glossary.forPrompt(glossaryText, target.code))
                    ensureActive()
                    val lock = Any()
                    // Every saved Gemini key shares one router: rotation, per-minute waits and daily parking, with live status.
                    val lastGemini = java.util.concurrent.atomic.AtomicReference<GeminiTranslateEvent?>(null)
                    fun status(ev: GeminiTranslateEvent?) = geminiStatusText(ev, done.size, cues.size)
                    // Every failed or slow try is written to the diagnostics log (`text:` lines) with Google's own reason, and the
                    // router waits with a countdown after three failures in a row instead of using all its tries in a minute.
                    val router = translator.geminiRouter(geminiHealth,
                        check = { ensureActive() }, patient = true, attemptTimeoutMs = TRANSLATE_ATTEMPT_TIMEOUT_MS,
                        trace = { line -> DiagLog.log("text", "translate: $line") }) { ev ->
                        if (ev !is GeminiTranslateEvent.Waiting) lastGemini.set(ev)
                        patch(job.id, progressOnly = true) { it.copy(message = status(ev)) }
                    }
                    val pastLines = com.ahcrazy.video2.core.util.SeriesLines(File(root, "series-lines")).recall(job.videoTitle)
                    // A batch Google's content filter refuses does not stop the others: they finish first, then the user is asked once.
                    // When the first few are all refused (it is the whole video, not a scene) the rest is not sent at all.
                    val refusal = java.util.concurrent.atomic.AtomicReference<GeminiRefusedException?>(null)
                    val refusedBatches = AtomicInteger()
                    val translatedBatches = AtomicInteger()
                    CloudSpeed.mapParallel(batches, limit = if (router.hasKeys) (router.projectCount * 2).coerceIn(CloudSpeed.PARALLEL, 12) else CloudSpeed.PARALLEL) { _, range ->
                        // Copies: other batches are being saved while this one is still being filled.
                        val pending = range.map { cues[it] }.filter { !done.containsKey(it.index) }.map { it.copy() }
                        val ready = try {
                            translateCloud(pending, SubLang.of(job.sourceLang), target, TranslatorProvider.of(job.translatorProvider),
                                TranslationPrompts.around(cues, range.first(), range.last(), base)
                                    .let { it.copy(similar = TranslationPrompts.similarNote(pastLines, pending.map { c -> c.original })) },
                                usage = usage, gemini = router,
                                fallbackAfterGemini = choices.getBoolean("fallback-${job.id}", false))
                            translatedBatches.incrementAndGet()
                            pending
                        } catch (e: GeminiRefusedException) {
                            refusal.set(e)
                            val kept = pending.filter { it.translated.isNotBlank() }
                            refusedLines.addAndGet(pending.size - kept.size)
                            DiagLog.log("translate", "content filter: Google refused a batch of ${pending.size} lines (${e.code})" +
                                (e.other?.let { ", the other providers did not take it either: ${it.take(120)}" } ?: ""))
                            if (refusedBatches.incrementAndGet() >= REFUSED_BATCHES_STOP && translatedBatches.get() == 0 && done.isEmpty()) throw e
                            kept
                        }
                        parts.save(ready)
                        synchronized(lock) {
                            ready.forEach { done[it.index] = it }
                            patch(job.id, progressOnly = true) { it.copy(progress = 0.65 + 0.30 * done.size / cues.size.coerceAtLeast(1),
                                message = usage.last?.let { engine -> "${engine.first} · ${engine.second} · ${done.size}/${cues.size}" } ?: status(lastGemini.get()) ?: it.message) }
                        }
                    }
                    refusal.get()?.let { if (!leaveRefused || done.isEmpty()) throw it }
                }
                ensureActive()
                CueJson.write(checkpoint, snapshot())
                cues = CueJson.read(checkpoint)
                parts.clear()
                // The proofreading pass is optional and runs once: a finished (or given-up) pass is saved so a resume skips it.
                val reviewMark = File(dir, "review-${target.code}.done")
                if (!reviewMark.exists()) {
                    cues = reviewTranslation(job, cues, target, check = { ensureActive() }) { n, total ->
                        patch(job.id, progressOnly = true) { it.copy(phase = TranslationPhase.TRANSLATING, progress = 0.95 + 0.02 * n / total.coerceAtLeast(1),
                            message = "براجع الترجمة ($n/$total) — اختياري، ممكن توقفه وتاخد النتيجة") }
                    }
                    ensureActive()
                    CueJson.write(checkpoint, cues)
                    reviewMark.writeText("1")
                    File(dir, "review-${target.code}.parts").deleteRecursively()
                }
                // Lines still left in the source language (or in Latin letters for an Arabic subtitle) are translated once more.
                val repairMark = File(dir, "repair-${target.code}.done")
                if (!repairMark.exists()) {
                    if (TranslationRepair.defects(cues, target.code).isNotEmpty()) {
                        patch(job.id, progressOnly = true) { it.copy(phase = TranslationPhase.TRANSLATING, progress = 0.97, message = "بصلّح السطور اللي فضلت من غير ترجمة") }
                        cues = repairTranslation(job, cues, target) { ensureActive() }
                        ensureActive()
                        CueJson.write(checkpoint, cues)
                    }
                    repairMark.writeText("1")
                }
                // The speech was not heard by Gemini (a text-only engine, or Gemini ran out): estimate the notes from the dialogue.
                if (cues.none { it.speaker.isNotBlank() }) {
                    patch(job.id, progressOnly = true) { it.copy(message = "بحلّل المتحدثين والنبرة من النص") }
                    cues = analyseFromText(job, cues)
                }
                // 4) Three SRT outputs registered on the video.
                ensureActive()
                synchronized(this@TranslationManager) {
                    ensureActive()
                    patch(job.id) { it.copy(phase = TranslationPhase.SAVING, progress = 0.97) }
                    exportSubtitles(job, video.localPath, cues, target)
                    com.ahcrazy.video2.core.util.SeriesLines(File(root, "series-lines")).remember(job.videoTitle, cues)
                    dir.listFiles { f -> f.name.startsWith("hls-audio.") }?.forEach { it.delete() }
                    patch(job.id) { it.copy(phase = TranslationPhase.DONE, progress = 1.0, cueCount = cues.size,
                        message = listOfNotNull(usage.summary(), refusedLines.get().takeIf { n -> n > 0 }?.let(GeminiRefusal::leftNote)).joinToString(" · ").ifBlank { null }) }
                    choices.edit().remove("autoresume-${job.id}").apply()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OfflineFailure) {
                DiagLog.log("translate", "local transcription failed", e)
                synchronized(this@TranslationManager) {
                    ensureActive()
                    patch(job.id) { it.copy(phase = TranslationPhase.FAILED, offlineIssue = e.issue.name, message = e.issue.ar) }
                }
            } catch (e: GeminiExhaustedException) {
                // Quota gone: keep every finished batch (checkpoint) and wait; pressing resume continues from the same line.
                DiagLog.log("translate", "gemini quota exhausted, paused", e)
                synchronized(this@TranslationManager) {
                    ensureActive()
                    patch(job.id) { it.copy(phase = TranslationPhase.PAUSED, message = (e.message ?: "حصة جمناي خلصت") + " — التقدم محفوظ، اضغط استئناف بعد ما الحصة ترجع") }
                }
            } catch (e: GeminiRefusedException) {
                // Google's content filter refused some lines: everything else is translated and saved, and the user decides about these.
                DiagLog.log("translate", "content filter refused some lines, paused for the user's choice", e)
                synchronized(this@TranslationManager) {
                    ensureActive()
                    patch(job.id) { it.copy(phase = TranslationPhase.PAUSED, message = GeminiRefusal.pausedMessage(refusedLines.get(), it.cueCount, e.code, e.other)) }
                }
            } catch (e: GeminiUnavailableException) {
                // Gemini kept failing (overloaded or unreachable) after the patient waits: the finished batches stay
                // saved and the card offers the same choice as after a spent quota: wait for Gemini, or go on with Groq/other keys.
                DiagLog.log("translate", "gemini unavailable, paused", e)
                synchronized(this@TranslationManager) {
                    ensureActive()
                    patch(job.id) { it.copy(phase = TranslationPhase.PAUSED, message = (e.message ?: "جمناي مش بيرد") + " — اضغط استئناف أو «كمّل بـ Groq»") }
                }
            } catch (e: Exception) {
                DiagLog.log("translate", "cloud job failed", e)
                synchronized(this@TranslationManager) {
                    ensureActive()
                    patch(job.id) { it.copy(phase = TranslationPhase.FAILED, message = e.message ?: "فشلت المهمة") }
                }
            }
        }
        cloudWorkers[job.id] = worker
        worker.invokeOnCompletion {
            KeepAlive.release(appContext, keepKey)
            synchronized(this) {
                if (!cloudWorkers.remove(job.id, worker)) return@synchronized
                val current = _jobs.value.firstOrNull { it.id == job.id } ?: return@synchronized
                if (current.phase !in ACTIVE) return@synchronized
                val retry = current.canRecover(false, choices.getInt("autoresume-${job.id}", 0))
                patch(job.id) { it.copy(phase = TranslationPhase.PAUSED, message = if (retry)
                    "انقطع التنفيذ، هكمل من آخر حفظ" else "انقطع التنفيذ، راجع المهمة قبل الاستئناف") }
                if (retry) scheduleRecovery(job.id)
            }
        }
        worker.start()
    }

    private val subtitleModes = mapOf("orig" to "original", "target" to "translated", "bilingual" to "bilingual")

    private fun subtitleDirectory(job: TranslationJob) = File(File(library.subtitlesDir, job.videoId), job.id)

    private fun exportSubtitles(job: TranslationJob, path: String, cues: List<SubCue>, target: SubLang) {
        val dir = subtitleDirectory(job).apply { mkdirs() }
        val files = subtitleModes.mapValues { (key, mode) ->
            File(dir, "$key.srt").also { atomicText(it, SrtCodec.write(cues, mode)) }.absolutePath
        }
        // Dubbing notes ride along so the dub does not have to upload the audio again; a failure here never fails the job.
        runCatching { com.ahcrazy.video2.data.dubbing.StoredAnalysisFile.write(File(dir, com.ahcrazy.video2.data.dubbing.StoredAnalysisFile.NAME), cues) }
        if (!library.attachSubtitles(job.videoId, path, files, target.code)) throw OfflineFailure(OfflineIssue.VIDEO)
    }

    /**
     * Speakers, male/female and tone for lines the transcription did not hear (a text-only engine did the speech), guessed
     * from the dialogue by a language model. Any failure just leaves the lines without notes: the dub then listens to the audio.
     */
    /**
     * Second pass over the finished translation by a language model (names, numbers, gender, tone across the whole video).
     * A batch that fails, comes back misaligned or changes numbers is left as it was: this step never fails the job.
     */
    private fun reviewTranslation(job: TranslationJob, cues: List<SubCue>, target: SubLang, check: () -> Unit = {},
                                  onStep: (Int, Int) -> Unit = { _, _ -> }): List<SubCue> {
        if (cues.none { it.translated.isNotBlank() }) return cues
        val (id, key) = chatProvider(job.translatorProvider) ?: return cues
        val router = if (id == "gemini") translator.geminiRouter(geminiHealth, check = check, stage = UsageStage.REVIEW, maxWaitMs = 25_000L) else null
        val notesFile = File(File(root, job.id), "notes-${target.code}.txt")
        val system = TranslationReview.system(target.englishName, if (notesFile.isFile) notesFile.readText() else "",
            Glossary.forPrompt(glossaryText, target.code))
        val out = ArrayList<SubCue>(cues.size)
        val batches = cues.chunked(if (id == "gemini") TranslationReview.GEMINI_BATCH else TranslationReview.BATCH)
        // A second, independent translation from another keyed model (never Gemini: its quota is kept) lets the reviewer judge two
        // versions instead of proofreading one. Where there is none (no other key, or it failed) the plain proofreading runs.
        val altId = listOf("groq", "cerebras", "sambanova", "nvidia", "cohere", "zai", "cloudflare", "openrouter")
            .firstOrNull { it != id && it in ChatClient.endpoints && settings.hasKey(it) }
        val notes = if (notesFile.isFile) notesFile.readText() else ""
        val glossary = Glossary.forPrompt(glossaryText, target.code)
        val altSystem = altId?.let {
            TranslationPrompts.translatorSystem(target.englishName, SubLang.of(job.sourceLang).takeUnless { s -> s == SubLang.AUTO }?.englishName,
                TranslationContext(title = job.videoTitle, notes = notes, glossary = glossary,
                    style = if (target == SubLang.AR) ArabicStyle.of(job.arabicStyle).instruction else ""))
        }
        val reviewDir = File(File(root, job.id), "review-${target.code}.parts")
        var gaveUp = false
        for ((n, batch) in batches.withIndex()) {
            check()
            onStep(n + 1, batches.size)
            // Lines the content filter refused (left untranslated by the user's choice) are not sent to it again here.
            if (batch.any { it.translated.isBlank() }) { out += batch; continue }
            val guidance = TranslationReview.guidance(
                if (target == SubLang.AR) ArabicStyle.of(job.arabicStyle).instruction else "",
                cues, n * (if (id == "gemini") TranslationReview.GEMINI_BATCH else TranslationReview.BATCH), batch.size)
            val savedReview = File(reviewDir, "$n.json")
            val prior = restoredReview(savedReview, batch)
            if (prior != null) { out += prior; continue }
            // Out of quota or Gemini unreachable: the rest of this optional pass is skipped, the translation is already complete.
            val alt = if (gaveUp || altId == null || altSystem == null) null else try {
                alternativeTranslation(altId, altSystem, batch, check)
            } catch (e: CancellationException) { throw e
            } catch (e: android.os.OperationCanceledException) { throw e
            } catch (e: Exception) { null }
            val revised = if (gaveUp) null else try {
                SubtitleText.parseNumbered(
                    if (alt != null) chatVia(id, key, TranslationReview.compareSystem(target.englishName, notes, glossary,
                            TranslationPrompts.speakerNote(batch)) + guidance,
                        TranslationReview.compareUser(batch.map { it.original }, batch.map { it.translated }, alt), router)
                    else chatVia(id, key, system + guidance,
                        TranslationReview.user(batch.map { it.original }, batch.map { it.translated }), router), batch.size)
            } catch (e: CancellationException) { throw e
            } catch (e: android.os.OperationCanceledException) { throw e
            } catch (e: GeminiExhaustedException) { gaveUp = true; null
            } catch (e: GeminiUnavailableException) { gaveUp = true; null
            } catch (e: GeminiRefusedException) { null // only this batch stays as it was translated
            } catch (e: Exception) { null }
            val accepted = if (revised == null) batch else batch.mapIndexed { i, c ->
                if (TranslationReview.accept(c.original, c.translated, revised[i])) c.copy(translated = revised[i]) else c
            }
            out += accepted
            if (revised != null) {
                reviewDir.mkdirs()
                runCatching { CueJson.write(savedReview, batch + accepted) }
                    .onFailure { DiagLog.log("translate", "review checkpoint failed", it) }
            }
        }
        return out
    }

    /** Takes out text a speech model invented (see [TranscriptCleaner]); a transcript that was nothing else fails with a clear reason. */
    private fun cleanTranscript(cues: List<SubCue>): List<SubCue> {
        val (cleaned, report) = TranscriptCleaner.clean(cues)
        if (report.changed) DiagLog.log("transcribe", "cleaned: ${report.summary()}")
        if (cleaned.isEmpty() && cues.isNotEmpty()) throw IllegalStateException("مفيش كلام حقيقي اتسمع في الفيديو ده — التفريغ كله كان تكرار أو إعلان ترجمة")
        return cleaned
    }

    /**
     * Translates once more the lines the translation left in the source language, with the line before and after each for meaning
     * (see [TranslationRepair]): a few requests at most. A request that fails or does not line up leaves its lines as they were,
     * so this step never fails the job. Lines with no translation at all (refused by Google's filter) are never sent again.
     */
    private fun repairTranslation(job: TranslationJob, cues: List<SubCue>, target: SubLang, check: () -> Unit = {}): List<SubCue> {
        val defects = TranslationRepair.defects(cues, target.code)
        if (defects.isEmpty()) return cues
        val (id, key) = chatProvider(job.translatorProvider) ?: return cues
        val router = if (id == "gemini") translator.geminiRouter(geminiHealth, check = check, stage = UsageStage.REVIEW, maxWaitMs = 25_000L) else null
        val notesFile = File(File(root, job.id), "notes-${target.code}.txt")
        val system = TranslationPrompts.translatorSystem(target.englishName,
            SubLang.of(job.sourceLang).takeUnless { it == SubLang.AUTO }?.englishName,
            TranslationContext(title = job.videoTitle, notes = if (notesFile.isFile) notesFile.readText() else "",
                style = if (target == SubLang.AR) ArabicStyle.of(job.arabicStyle).instruction else "",
                glossary = Glossary.forPrompt(glossaryText, target.code))) + TranslationRepair.systemNote(target.englishName)
        val wanted = defects.toSet()
        val out = cues.toMutableList()
        var fixed = 0
        val requests = TranslationRepair.plan(defects, cues.size).map { part -> part.filter { cues[it].translated.isNotBlank() } }.filter { it.isNotEmpty() }
        for (positions in requests) {
            check()
            val lines = positions.map { cues[it] }
            val reply: List<String>? = try {
                SubtitleText.parseNumbered(chatVia(id, key, system.withSpeakers(lines), SubtitleText.numbered(lines.map { it.original }), router), lines.size)
            } catch (e: CancellationException) { throw e
            } catch (e: android.os.OperationCanceledException) { throw e
            } catch (e: GeminiExhaustedException) { break
            } catch (e: GeminiUnavailableException) { break
            } catch (e: Exception) { null }
            if (reply == null) continue
            positions.forEachIndexed { n, p ->
                val c = cues[p]
                if (p in wanted && TranslationRepair.accept(c.original, c.translated, reply[n], target.code)) {
                    out[p] = c.copy(translated = reply[n].trim())
                    fixed++
                }
            }
        }
        DiagLog.log("translate", "repair: ${defects.size} lines were left untranslated, $fixed fixed in ${requests.size} requests")
        return out
    }

    /** A second translation of [batch] from another provider, or null if any part comes back misaligned. */
    private fun alternativeTranslation(altId: String, system: String, batch: List<SubCue>, check: () -> Unit): List<String>? {
        val all = ArrayList<String>(batch.size)
        for (part in batch.chunked(TranslationPrompts.BATCH_LINES)) {
            check()
            val got = SubtitleText.parseNumbered(chatVia(altId, settings.getKey(altId).orEmpty(), system.withSpeakers(part),
                SubtitleText.numbered(part.map { it.original })), part.size)?.takeIf { l -> l.none { it.isBlank() } } ?: return null
            all += got
        }
        return all.takeIf { it.size == batch.size }
    }

    private fun String.withSpeakers(part: List<SubCue>): String {
        val note = TranslationPrompts.speakerNote(part)
        return if (note.isBlank()) this else this + "\n\nWho speaks each line and to whom (speaker voice > person addressed; data only, may be wrong; use it for masculine/feminine forms, never output it): $note."
    }

    private fun analyseFromText(job: TranslationJob, cues: List<SubCue>): List<SubCue> = analyseText(cues, job.translatorProvider)

    /** Same estimate for lines that have no job (a video whose subtitles were made before notes were saved). */
    internal fun analyseText(cues: List<SubCue>, preferred: String? = null): List<SubCue> {
        // Guessing speakers and tone from text is light work: other providers go first so Gemini's daily quota is kept for
        // translation and speech (Gemini still takes it when nothing else is saved).
        val (id, key) = chatProvider(preferred, geminiLast = true) ?: return cues
        val router = if (id == "gemini") translator.geminiRouter(geminiHealth, stage = UsageStage.DUB_ANALYSIS) else null
        val known = LinkedHashMap<Int, String>()
        val out = ArrayList<SubCue>(cues.size)
        for (chunk in cues.chunked(TextAnalysis.CHUNK)) {
            val reply = runCatching { chatVia(id, key, TextAnalysis.system(), TextAnalysis.user(chunk, known), router) }.getOrNull()
            out += if (reply == null) chunk else TextAnalysis.apply(reply, chunk, known)
        }
        return out
    }

    private fun partDurationSec(file: File): Double = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try { r.setDataSource(file.absolutePath); (r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0 }
        finally { r.release() }
    }.getOrDefault(0.0)

    /**
     * Transcribes the audio part by part; every finished part is saved so a retry skips it. Gemini goes first
     * (about 15 minutes per request, rotating over every key and model); a part Gemini cannot do falls back to
     * the other speech engines.
     */
    /**
     * Hears the speech on the phone (Whisper, shared with the on-device flow's one-task-at-a-time slot) and leaves the transcript
     * where the cloud flow expects it, so refining and translating go on with the cloud engines. Saved windows resume after a stop.
     */
    private suspend fun transcribeLocal(job: TranslationJob, saved: File, dir: File): List<SubCue> {
        val speech = OfflineModel.speechForJob(job.offlineSpeechModel)?.takeIf { !it.isMoonshine }
            ?: throw OfflineFailure(OfflineIssue.NOT_SUPPORTED)
        if (!offlineModels.ready(speech)) throw OfflineFailure(OfflineIssue.MISSING_MODELS)
        val source = SubLang.of(job.sourceLang)
        val gate = job.offlineSilenceGate && supportsSilenceGate(source.code, speech)
        val running = currentCoroutineContext()
        patch(job.id) { it.copy(phase = TranslationPhase.EXTRACTING, progress = 0.03, message = "بفرّغ الصوت على الجهاز (${speech.label})") }
        val input = if (!HlsAudioJoin.isPlaylist(saved)) saved else withContext(Dispatchers.IO) {
            try { HlsAudioJoin.resolve(saved, dir) { running.ensureActive() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw OfflineFailure(OfflineIssue.AUDIO) }
        }
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
            val accepted = try {
                offlineWork.submit(OfflineWorkKind.SUBTITLES, job.id, onFinish = { error ->
                    if (cont.isActive) when {
                        error == null -> cont.resumeWith(Result.success(Unit))
                        OfflineWork.cancelled(error) -> cont.resumeWith(Result.failure(IllegalStateException("التفريغ على الجهاز اتوقّف. ابدأ مهمة جديدة وهيكمّل من المحفوظ.")))
                        else -> cont.resumeWith(Result.failure(error))
                    }
                }) { signal, notify ->
                    offline.transcribeOnly(dir, input, source, speech, signal, job.offlineFastSpeech, job.offlinePreset, OfflineStats(), gate) { phase, progress, count, checkpoint ->
                        patch(job.id, progressOnly = !checkpoint) { it.copy(phase = phase, progress = progress.coerceAtMost(0.5), cueCount = count) }
                        notify(progress)
                    }
                }
            } catch (e: Exception) { cont.resumeWith(Result.failure(e)); return@suspendCancellableCoroutine }
            if (!accepted) cont.resumeWith(Result.failure(IllegalStateException("في مهمة تانية شغالة على الجهاز دلوقتي. استنّى تخلص وابدأ تاني.")))
            cont.invokeOnCancellation { offlineWork.cancel(OfflineWorkKind.SUBTITLES, job.id) }
        }
        return CueJson.read(File(dir, "cues-original.json"))
    }

    /** The audio language to transcribe from a file with several audio tracks: the language the user named, never the language of the translation. */
    private fun audioChoiceFor(job: TranslationJob) =
        AudioChoice(prefer = job.sourceLang.takeIf { it != SubLang.AUTO.code }, avoid = job.targetLang)

    /** The transcript stored inside the video file when there is a usable one (see [EmbeddedSubtitles]); null means transcribe. */
    private suspend fun CoroutineScope.embeddedTranscript(job: TranslationJob, video: SavedVideo): EmbeddedTranscript? {
        if (STTProvider.of(job.sttProvider) != STTProvider.AUTO) return null
        val saved = File(video.localPath)
        if (!saved.isFile || HlsAudioJoin.isPlaylist(saved)) return null
        patch(job.id, progressOnly = true) { it.copy(phase = TranslationPhase.EXTRACTING, message = "بدوّر على ترجمة جوه الفيديو…") }
        val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            EmbeddedSubtitles.transcript(appContext, saved, job.sourceLang, job.targetLang, video.durationSec) { ensureActive() }
        }
        patch(job.id, progressOnly = true) { it.copy(message = found?.let { f -> "استخدمت الترجمة اللي جوه الفيديو (${f.language}، ${f.cues.size} سطر) بدل التفريغ" }) }
        return found
    }

    private suspend fun CoroutineScope.transcribeCloud(job: TranslationJob, saved: File, dir: File): List<SubCue> {
        patch(job.id) { it.copy(phase = TranslationPhase.EXTRACTING, progress = 0.05) }
        // A downloaded HLS folder is first joined into one audio file; the platform readers cannot open playlists.
        val video = if (!HlsAudioJoin.isPlaylist(saved)) saved else {
            patch(job.id, progressOnly = true) { it.copy(message = "بجهّز صوت قائمة HLS…") }
            try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HlsAudioJoin.resolve(saved, dir) { ensureActive() } } }
            catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
            catch (e: Exception) { throw IllegalStateException(e.message ?: "ما قدرناش نجهّز صوت قائمة HLS. نزّل الفيديو تاني.") }
        }
        // Some containers (Matroska, WebM, TS...) are not opened by the platform extractor: convert the audio with Media3 and go on.
        var audioFile = video
        val parts = try {
            AudioExtractor.extractLarge(video, File(dir, "audio"), audioChoiceFor(job)) { ensureActive() }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
        catch (first: Exception) {
            patch(job.id, progressOnly = true) { it.copy(message = "صيغة الفيديو مش مدعومة مباشرة، بحوّل الصوت الأول…") }
            try {
                audioFile = AudioTranscode.toM4a(appContext, video, File(dir, "audio-converted.m4a"))
                File(dir, "audio").deleteRecursively()
                AudioExtractor.extractLarge(audioFile, File(dir, "audio")) { ensureActive() }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
            catch (second: Exception) {
                throw IllegalStateException("ما قدرناش نقرا صوت الفيديو ده (الصيغة مش مدعومة أو الملف تالف). جرّب تنزّله تاني أو بصيغة MP4. التفاصيل: ${first.message?.take(80)}")
            }
        }
        val finished = AtomicInteger()
        val lastGemini = java.util.concurrent.atomic.AtomicReference<GeminiTranslateEvent?>(null)
        val wantsGemini = job.sttProvider == "auto" || job.sttProvider == "gemini"
        val router = if (wantsGemini) translator.geminiRouter(geminiHealth, check = { ensureActive() },
            models = GeminiTranscriber.models(speakersOnDevice = com.ahcrazy.video2.data.dubbing.SpeakerModel.isReady(appContext)), paceMs = GeminiTranscriber.PACE_MS,
            stage = UsageStage.TRANSCRIBE) { ev ->
            if (ev !is GeminiTranslateEvent.Waiting) lastGemini.set(ev)
            patch(job.id, progressOnly = true) { it.copy(message = geminiTranscribeStatus(ev, finished.get(), parts.size)) }
        }.takeIf { it.hasKeys } else null
        fun report() = patch(job.id) {
            val n = finished.get()
            it.copy(phase = TranslationPhase.TRANSCRIBING, progress = 0.1 + 0.3 * n / parts.size,
                message = (if (router != null) geminiTranscribeStatus(lastGemini.get(), n, parts.size) else null)
                    ?: if (parts.size > 1) "خلص $n من ${parts.size} أجزاء" else null)
        }
        ensureActive()
        report()
        val source = SubLang.of(job.sourceLang)
        val hint = transcriptionHint(job)
        val jobContext = currentCoroutineContext().minusKey(kotlin.coroutines.ContinuationInterceptor)
        // One request per part, so as many parts at once as there are Google projects (keys of one project share a quota).
        val results = CloudSpeed.mapParallel(parts, limit = (router?.projectCount ?: CloudSpeed.PARALLEL).coerceIn(1, 10)) { i, part ->
            val saved = File(dir, "stt2-part-$i.json")
            val cues = if (saved.exists()) CueJson.read(saved) else {
                val viaGemini = router?.let { r ->
                    try {
                        val duration = partDurationSec(part.file)
                        snapToSpeech(GeminiTranscriber.transcribe(r, part.file, source, duration, hint), part.file, File(dir, "snap-$i.pcm"))
                    } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
                    catch (e: Exception) { // exhausted, unreachable or unreadable: the other engines take this part
                        patch(job.id, progressOnly = true) { it.copy(message = "جمناي فشل في جزء ${i + 1}: ${e.message?.take(100) ?: e.javaClass.simpleName} — بكمّل بمزود تاني") }
                        null
                    }
                }
                val plain = viaGemini ?: stt.transcribe(SttClient.order(job.sttProvider, job.sourceLang) { settings.hasKey(it) }, part.file, job.sourceLang,
                    checkCancelled = { ensureActive() })
                // Gemini's lines, a second engine's opinion on the words (the saved file already holds the settled lines).
                // This block is plain blocking code on an IO thread: the suspending second opinion runs in a child of the job's own coroutine
                // (its Job, no dispatcher), so a stopped job stops it too.
                (if (viaGemini != null) kotlinx.coroutines.runBlocking(jobContext) { withSecondOpinion(job, part.file, plain, i) } else plain)
                    .also { CueJson.write(saved, it) }
            }
            finished.incrementAndGet()
            if (isActive) report()
            cues
        }
        val audioSource = audioFile
        val first = mutableListOf<SubCue>()
        parts.zip(results).forEachIndexed { partIndex, (part, cues) ->
            cues.filter { it.original.isNotBlank() }.forEach { c ->
                // A speaker label only means something inside the request that produced it, so it gets the part number.
                first += c.copy(index = first.size, startSec = c.startSec + part.offsetSec, endSec = c.endSec + part.offsetSec,
                    original = SubtitleText.oneLine(c.original),
                    speaker = if (c.speaker.isBlank()) "" else "p$partIndex:${c.speaker}")
            }
        }
        // The second pass is a bonus: never let it hold the job (a stuck request would freeze the bar at 40%).
        patch(job.id, progressOnly = true) { it.copy(message = "بدوّر على الفجوات في التفريغ…") }
        val all: List<SubCue> = if (first.isEmpty()) first else
            kotlinx.coroutines.withTimeoutOrNull(20 * 60_000L) { fillGaps(job, audioSource, dir, first, parts, router, source) } ?: first
        if (all.isEmpty()) throw IllegalStateException("التفريغ رجع فاضي — راجع المفتاح أو جرّب فيديو تاني")
        patch(job.id) { it.copy(message = null) }
        // Long utterances become several short cues so each subtitle fits the screen and is translated on its own.
        // The same person gets the same speaker label in every 15-minute part (and so the same dubbing voice).
        val unified = com.ahcrazy.video2.core.dubbing.unifySpeakerLabels(all)
        if (all.none { it.speaker.isNotBlank() }) DiagLog.log("transcribe", "speakers: this transcript has no speaker labels (speech-only model or other engine); " +
            "the dub uses the on-device speaker model if it is installed, else guesses from the text")
        // Watch this number: a film with 3 characters should end with about 3 speakers, not one per part and cut.
        DiagLog.log("transcribe", "speakers: ${all.map { it.speaker }.filter { it.isNotBlank() }.toSet().size} labels from the model, " +
            "${unified.map { it.speaker }.filter { it.isNotBlank() }.toSet().size} after matching them across parts and cuts")
        return SrtCodec.splitLong(unified)
    }

    /**
     * A second speech engine hears the part Gemini transcribed, and a text model of another family settles the lines the two heard
     * differently (see [TranscriptConsensus]): the words of a line may change, never its times or its speaker. Anything that goes wrong
     * (no second engine with a key, a limit, no answer from the judge) leaves Gemini's lines as they were.
     */
    private suspend fun withSecondOpinion(job: TranslationJob, audio: File, gemini: List<SubCue>, partIndex: Int): List<SubCue> {
        if (gemini.isEmpty() || !settings.transcribeConsensus.first()) return gemini
        val engines = SttClient.order("auto", job.sourceLang) { settings.hasKey(it) }.filter { settings.hasKey(it) }
        if (engines.isEmpty()) return gemini
        val ctx = currentCoroutineContext()
        return try {
            com.ahcrazy.video2.data.dubbing.timedStep("transcribe: second opinion on part ${partIndex + 1}") {
                val second = stt.transcribe(engines, audio, job.sourceLang, checkCancelled = { ctx.ensureActive() })
                val differing = TranscriptConsensus.disagreements(gemini, second)
                val chosen = LinkedHashMap<Int, String>()
                var asked = 0
                for (batch in differing.chunked(TranscriptConsensus.BATCH)) {
                    ctx.ensureActive()
                    val reply = askAnyChat(TranscriptConsensus.judgeSystem(job.sourceLang), TranscriptConsensus.judgeUser(batch),
                        TextStage.CHECK, avoidFamily = ModelFamily.ofProvider("gemini"))
                    if (reply == null) break // nobody answered: the rest keeps Gemini's words
                    asked += batch.size
                    chosen.putAll(TranscriptConsensus.parseChoices(reply, batch))
                }
                DiagLog.log("transcribe", "second opinion on part ${partIndex + 1}: ${TranscriptConsensus.report(gemini, second, differing, asked, chosen).summary()}")
                TranscriptConsensus.apply(gemini, chosen)
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
        catch (e: Exception) {
            DiagLog.log("transcribe", "second opinion on part ${partIndex + 1} skipped: ${e.message?.take(120) ?: e.javaClass.simpleName}")
            gemini
        }
    }

    /** The Arabic style chosen for the newest translation of this video ("msa", "egyptian", "gulf"), or null. */
    fun arabicStyleFor(videoId: String): String? = _jobs.value.lastOrNull { it.videoId == videoId }?.arabicStyle

    /** Background for the dub script pass: title, scene notes of the translation, the viewer's glossary and what earlier episodes taught. */
    fun dubBackground(videoId: String, videoTitle: String, targetCode: String): String = runCatching {
        val notes = _jobs.value.lastOrNull { it.videoId == videoId }?.let { File(File(root, it.id), "notes-$targetCode.txt") }
            ?.takeIf { it.isFile }?.readText().orEmpty().take(1_500)
        val glossary = Glossary.forPrompt(glossaryText, targetCode).take(1_000)
        val memory = com.ahcrazy.video2.core.util.SeriesMemory(File(root, "series")).recall(videoTitle).take(800)
        buildString {
            if (videoTitle.isNotBlank()) append("Video title: ${com.ahcrazy.video2.core.util.SubtitleText.oneLine(videoTitle).take(200)}\n")
            if (notes.isNotBlank()) append("Notes:\n$notes\n")
            if (glossary.isNotBlank()) append("Terms to use exactly (term = translation):\n$glossary\n")
            if (memory.isNotBlank()) append("Known from earlier episodes:\n$memory\n")
        }.trim()
    }.getOrDefault("")

    /** Names and terms the series already taught us, so the speech model spells them the same way from the first line. */
    private fun transcriptionHint(job: TranslationJob): String = runCatching {
        val terms = Glossary.parse(glossaryText).map { it.source }.distinct().take(60)
        val memory = com.ahcrazy.video2.core.util.SeriesMemory(File(root, "series")).recall(job.videoTitle).take(1_200)
        GeminiTranscriber.hintText(job.videoTitle, terms, memory)
    }.getOrDefault("")

    /**
     * Moves each line of a model-timed part to where the voice really starts and stops (see [TimingSnap]).
     * Anything that goes wrong (undecodable audio, music under everything) keeps the model's own times.
     */
    private fun snapToSpeech(cues: List<SubCue>, audio: File, scratch: File): List<SubCue> {
        if (cues.isEmpty()) return cues
        return runCatching {
            val mask = com.ahcrazy.video2.core.util.TimingSnap.speechMask(
                com.ahcrazy.video2.data.offline.partLoudnessDb(audio, scratch, android.os.CancellationSignal())) ?: return cues
            val sorted = cues.sortedBy { it.startSec }
            // First the whole-minute offset (a model that runs late or drifts), then each line to its voice edges.
            val aligned = com.ahcrazy.video2.core.util.TimingSnap.align(sorted, mask)
            if (aligned.moved > 0) DiagLog.log("timing", "aligned: ${aligned.moved} of ${aligned.offsets.size} minutes moved as a whole, " +
                "largest ${"%.2f".format(aligned.largest)} s")
            com.ahcrazy.video2.core.util.TimingSnap.snap(aligned.cues, mask).mapIndexed { n, c -> c.copy(index = n) }.also { snapped ->
                val moved = snapped.indices.count { kotlin.math.abs(snapped[it].startSec - sorted[it].startSec) > 0.05 }
                val mean = snapped.indices.map { kotlin.math.abs(snapped[it].startSec - sorted[it].startSec) }.average()
                DiagLog.log("timing", "snapped $moved of ${cues.size} lines, mean start shift ${"%.2f".format(mean)} s")
            }
        }.getOrElse { if (it is kotlin.coroutines.cancellation.CancellationException) throw it else cues }
    }

    /**
     * Second pass over the empty stretches: the first pass can skip a quiet or fast part of a long recording. Each
     * stretch of 25 seconds or more with no lines is cut out (with a little padding) and transcribed again, at most
     * six of them, and only lines that don't overlap existing ones are added. Failure here keeps the first pass.
     */
    private suspend fun CoroutineScope.fillGaps(job: TranslationJob, video: File, dir: File, cues: List<SubCue>,
                                                parts: List<AudioPart>, router: GeminiTranslateRouter?, source: SubLang): List<SubCue> {
        if (router == null) return cues
        val last = parts.lastOrNull() ?: return cues
        val total = last.offsetSec + partDurationSec(last.file)
        var out = cues
        // Sentences cut by a part boundary: listen again to a window across each cut (at most 8 of them).
        for ((n, cut) in ChunkSeams.boundaries(parts.map { it.offsetSec }).take(8).withIndex()) {
            ensureActive()
            runCatching {
                val from = (cut - ChunkSeams.WINDOW_SEC).coerceAtLeast(0.0)
                val to = (cut + ChunkSeams.WINDOW_SEC).coerceAtMost(total)
                val saved = File(dir, "seam-${from.toInt()}-${to.toInt()}.json")
                val found = if (saved.exists()) CueJson.read(saved) else {
                    val window = AudioExtractor.extractWindow(video, File(dir, "seam-audio-$n"), from, to, audioChoiceFor(job)) { ensureActive() }
                        ?: return@runCatching
                    val got = GeminiTranscriber.transcribe(router, window.file, source, partDurationSec(window.file), transcriptionHint(job))
                        .filter { it.original.isNotBlank() }
                        .map { it.copy(startSec = it.startSec + window.offsetSec, endSec = it.endSec + window.offsetSec,
                            original = SubtitleText.oneLine(it.original), speaker = if (it.speaker.isBlank()) "" else "s$n:${it.speaker}") }
                    CueJson.write(saved, got)
                    got
                }
                out = ChunkSeams.apply(out, found, cut)
            }.onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
        }
        for ((n, gap) in TranscriptGaps.find(cues, total).withIndex()) {
            ensureActive()
            runCatching {
                val from = (gap.startSec - TranscriptGaps.PAD_SEC).coerceAtLeast(0.0)
                val to = gap.endSec + TranscriptGaps.PAD_SEC
                val saved = File(dir, "gap-${from.toInt()}-${to.toInt()}.json")
                val found = if (saved.exists()) CueJson.read(saved) else {
                    val window = AudioExtractor.extractWindow(video, File(dir, "gap-audio-$n"), from, to, audioChoiceFor(job)) { ensureActive() }
                        ?: return@runCatching
                    val got = GeminiTranscriber.transcribe(router, window.file, source, partDurationSec(window.file), transcriptionHint(job))
                        .filter { it.original.isNotBlank() }
                        .map { it.copy(startSec = it.startSec + window.offsetSec, endSec = it.endSec + window.offsetSec,
                            speaker = if (it.speaker.isBlank()) "" else "g$n:${it.speaker}") }
                    CueJson.write(saved, got)
                    got
                }
                if (found.isNotEmpty()) out = TranscriptGaps.merge(out, found)
            }.onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
        }
        return out
    }

    /** Fills in translations; a reply that does not line up is retried in two smaller halves. */
    private fun CoroutineScope.translateCloud(cues: List<SubCue>, source: SubLang, target: SubLang, provider: TranslatorProvider,
                                              context: TranslationContext, allowKeyless: Boolean = true,
                                              usage: ModelUsage? = null, gemini: GeminiTranslateRouter? = null,
                                              fallbackAfterGemini: Boolean = true, refused: GeminiRefusedException? = null) {
        ensureActive()
        try {
            val out = translator.translateBatch(cues, source, target, provider, context, allowKeyless, usage, gemini, fallbackAfterGemini, refused)
            cues.forEachIndexed { i, c -> c.translated = out[i] }
        } catch (e: AlignmentException) {
            if (cues.size == 1) throw e
            // Lines Google's filter refused are not sent to Gemini again in smaller pieces.
            val skip = refused ?: e.refused
            val half = cues.size / 2
            val left = cues.subList(0, half)
            val right = cues.subList(half, cues.size)
            translateCloud(left, source, target, provider,
                context.copy(after = right.take(3).map { it.original }), allowKeyless, usage, gemini, fallbackAfterGemini, skip)
            translateCloud(right, source, target, provider,
                context.copy(before = (context.before + left.map { it.original }).takeLast(8)), allowKeyless, usage, gemini, fallbackAfterGemini, skip)
        }
    }

    /** The first language model the user has a key for, in the refiner's usual order. */
    private fun chatProvider(preferred: String? = null, geminiLast: Boolean = false): Pair<String, String>? {
        val others = listOf("groq", "cerebras", "sambanova", "nvidia", "cohere", "zai", "cloudflare", "openrouter")
        val id = (if (geminiLast) others + "gemini" else listOfNotNull(preferred) + "gemini" + others)
            .firstOrNull { it in ChatClient.endpoints && settings.hasKey(it) } ?: return null
        return settings.getKey(id)?.let { id to it }
    }

    /**
     * One short summary and name glossary for the whole video, so batches translated side by side
     * still agree. Optional: a failure only means translating without it.
     */
    private fun translationNotes(job: TranslationJob, cues: List<SubCue>, target: SubLang, saved: File, scene: String = ""): String {
        val memory = com.ahcrazy.video2.core.util.SeriesMemory(File(root, "series"))
        val own = if (saved.exists()) saved.readText() else {
            val (id, key) = chatProvider(job.translatorProvider) ?: return ""
            runCatching {
                TranslationPrompts.cleanNotes(chatVia(id, key, TranslationPrompts.briefSystem(target.englishName),
                    TranslationPrompts.briefSample(job.videoTitle, cues))).also { atomicText(saved, it) }
            }.getOrDefault("")
        }
        // Each episode's notes join the series memory, and earlier episodes' names and terms go into this episode's context.
        val combined = memory.withMemory(job.videoTitle, own)
        if (own.isNotBlank()) memory.remember(job.videoTitle, own)
        // Wording the user fixed by hand in earlier videos is offered as a preference.
        val learned = learnedEdits.notes()
        return listOf(combined, scene, learned).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    /**
     * Scene-aware translation: a few stills sampled across the video go to Gemini once, and its short brief (who is talking to
     * whom, setting, things on screen) becomes translator context. Kept in the job folder; any failure only means no brief.
     * Needs a Gemini key. A saved HLS folder has its picture segments joined first.
     */
    private fun sceneBrief(job: TranslationJob, video: SavedVideo, dir: File): String {
        val saved = File(dir, "scene-brief.txt")
        if (saved.isFile) return runCatching { saved.readText() }.getOrDefault("")
        return try {
            val file = framesSource(video, dir)
            val router = translator.geminiRouter(geminiHealth, stage = UsageStage.REVIEW)
            if (!router.hasKeys || !file.isFile) return ""
            val duration = VideoFrames.durationSec(file)
            val frames = VideoFrames.sampleAt(file, VideoFrames.timesFor(duration, SceneBrief.FRAMES))
            if (frames.size < 3) return ""
            val notes = SceneBrief.asNotes(GeminiVision.ask(router, SceneBrief.prompt(job.videoTitle, frames), frames))
            if (notes.isNotBlank()) atomicText(saved, notes)
            notes
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { "" }
    }

    /** A Gemini router for requests that carry pictures (scene brief, on-screen text, the narrator's descriptions). */
    internal fun visionRouter() = translator.geminiRouter(geminiHealth, stage = UsageStage.REVIEW)

    /** A file the platform can take pictures from: the video itself, or for a saved HLS folder its picture segments joined into one file. */
    internal fun framesSource(video: SavedVideo, dir: File, check: () -> Unit = {}): File {
        val saved = File(video.localPath)
        if (!HlsAudioJoin.isPlaylist(saved)) return saved
        return HlsAudioJoin.resolve(saved, File(dir, "hls-frames").apply { mkdirs() }, true, check)
    }

    /**
     * On-screen text translation: reads signs, messages and titles in stills of the video with Gemini and returns them,
     * translated, as subtitle cues. Throws a readable error when there is no Gemini key or no plain video file.
     */
    internal suspend fun onScreenTextCues(video: SavedVideo, target: SubLang, onStep: (Int, Int) -> Unit = { _, _ -> }): List<SubCue> =
        onScreenText(video, target, onStep).first

    /** Same as [onScreenTextCues], and also where each text is in the picture (for burning it in place). */
    internal suspend fun onScreenText(video: SavedVideo, target: SubLang, onStep: (Int, Int) -> Unit = { _, _ -> }): Pair<List<SubCue>, List<Placement>> =
        withContext(Dispatchers.IO) {
            val file = try { framesSource(video, File(root, "frames-" + video.id)) { ensureActive() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw IllegalStateException(e.message ?: "مقدرتش أجهّز لقطات من الفيديو ده") }
            if (!file.isFile) throw IllegalStateException("ملف الفيديو مش موجود. نزّله تاني.")
            val router = translator.geminiRouter(geminiHealth, check = { ensureActive() }, stage = UsageStage.REVIEW)
            if (!router.hasKeys) throw IllegalStateException("محتاج مفتاح Gemini من الإعدادات")
            val duration = VideoFrames.durationSec(file).takeIf { it > 0 } ?: video.durationSec ?: 0.0
            val times = OnScreenText.frameTimes(duration)
            val frames = VideoFrames.sampleAt(file, times)
            if (frames.isEmpty()) throw IllegalStateException("مقدرتش أخد لقطات من الفيديو")
            val batches = frames.chunked(OnScreenText.BATCH)
            var refusedStills = 0
            val seen = batches.flatMapIndexed { i, batch ->
                ensureActive()
                onStep(i + 1, batches.size)
                // Stills Google's content filter refuses are left out; the text on the others is still read.
                try { OnScreenText.parse(GeminiVision.ask(router, OnScreenText.prompt(batch, target.englishName), batch, OnScreenText.schema()), batch) }
                catch (e: GeminiRefusedException) { if (++refusedStills == batches.size) throw e; emptyList() }
            }
            OnScreenText.cues(seen, duration) to OnScreenText.placements(seen, duration)
        }

    /** Gemini goes through the key-rotating router (when it has keys); every other provider uses the plain chat client. [usage] learns which model answered. */
    private fun chatVia(id: String, key: String, system: String, user: String,
                        router: GeminiTranslateRouter? = null, usage: ModelUsage? = null): String {
        val r = router ?: if (id == "gemini") translator.geminiRouter(geminiHealth, stage = UsageStage.REVIEW) else null
        if (r != null && r.hasKeys) return r.run(system, user).also { usage?.used("gemini", it.model) }.text
        return chat.chatKeys(id, settings.getKeys(id).ifEmpty { listOf(key) }, system, user, usage = usage)
    }

    /**
     * One text request to the first language model that answers, in the order of [TextRouting] for the [stage] (a meaning check
     * prefers a provider whose model family is not [avoidFamily], the family of the model that wrote what it judges).
     * Null when no key is saved or every provider failed, so callers can simply keep their original text.
     */
    internal suspend fun askAnyChat(system: String, user: String, stage: TextStage = TextStage.WORDING,
                                    avoidFamily: String? = null): String? = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val keyed = ChatClient.endpoints.keys.filter { settings.hasKey(it) }
        logTextProviders(keyed)
        // Batches asked at the same time each carry their own notes (see AskNotes); the two fields below are for the callers that ask one at a time.
        val notes = ctx[AskNotes]
        sizeSkip = false
        answerFamily = null
        notes?.reset()
        for (id in TextRouting.order(keyed, stage, avoidFamily)) {
            ctx.ensureActive()
            // A request over a provider's per-request limit (Groq's free minute budget) can never work there: skip it and say so.
            if (ProviderProfiles.tooLarge(id, system, user)) {
                sizeSkip = true
                notes?.sizeSkipped = true
                com.ahcrazy.video2.data.DiagLog.log("text", "$id skipped: this request is about ${ProviderProfiles.estimateTokens(system, user)} tokens, " +
                    "over its ${ProviderProfiles.maxRequestTokens(id)} token limit")
                continue
            }
            // Gemini's router waits (up to 35 min) when every key rests; a dub's text steps must not sit there, so a resting
            // Gemini is skipped for a few minutes and every request goes straight to the other providers.
            if (id == "gemini" && System.currentTimeMillis() < geminiTextSkipUntil) continue
            val key = settings.getKey(id) ?: continue
            val r = askOne(id, key, system, user, ASK_ANY_TIMEOUT_MS, GeminiThinking.LOW)
            if (r.text != null) {
                answerFamily = ModelFamily.of(id, r.model)
                notes?.family = answerFamily
                com.ahcrazy.video2.data.DiagLog.log("text", "${stage.name.lowercase()}: ${id}${r.model?.let { "/$it" }.orEmpty()} answered in ${r.ms / 1000} s")
                return@withContext r.text
            }
            com.ahcrazy.video2.data.DiagLog.log("text", TextTrace.noAnswer(id, r.ms, ASK_ANY_TIMEOUT_MS, r.failure, r.emptyReply))
            // A refusal by the content filter is about this text only: the next request may go to Gemini as usual.
            if (id == "gemini" && !r.refused) geminiTextSkipUntil = System.currentTimeMillis() + GEMINI_TEXT_SKIP_MS
        }
        null
    }

    /**
     * One request to one provider, with the dub text steps' settings: the limit interrupts the blocking request chain (see
     * BlockingDeadline; a plain withTimeoutOrNull only returned after it ended), Gemini thinks as little as [effort] says and a
     * hanging Gemini attempt is cut after 45 s so the next model or key runs. A reasoning model's `<think>` block is not part of the answer.
     */
    private suspend fun askOne(id: String, key: String, system: String, user: String, limitMs: Long, effort: String): ProviderAnswer {
        var failure: String? = null
        var refused = false
        val usage = ModelUsage()
        val started = System.nanoTime()
        val reply = com.ahcrazy.video2.core.util.BlockingDeadline.run(limitMs) { inner ->
            val router = if (id == "gemini") translator.geminiRouter(geminiHealth, check = { inner.ensureActive() }, stage = UsageStage.REVIEW,
                effort = effort, attemptTimeoutMs = TEXT_ATTEMPT_TIMEOUT_MS,
                trace = { line -> com.ahcrazy.video2.data.DiagLog.log("text", line) }) else null
            runCatching { chatVia(id, key, system, user, router, usage) }
                .onFailure {
                    if (it is kotlin.coroutines.cancellation.CancellationException || it is InterruptedException) throw it
                    refused = it is GeminiRefusedException
                    failure = it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName
                }.getOrNull()
        }
        val answer = reply?.let { SubtitleText.stripReasoning(it) }?.takeIf { it.isNotBlank() }
        return ProviderAnswer(answer, usage.last?.second, (System.nanoTime() - started) / 1_000_000L, failure, emptyReply = reply != null && answer == null, refused = refused)
    }

    /** Asks ONE provider (no fallback, no size skip, thinking as in a real translation): for the side-by-side model comparison. */
    internal suspend fun askProvider(id: String, system: String, user: String, limitMs: Long = 120_000L): ProviderAnswer = withContext(Dispatchers.IO) {
        val key = settings.getKey(id) ?: return@withContext ProviderAnswer(null, null, 0L, "no key saved")
        askOne(id, key, system, user, limitMs, GeminiThinking.MEDIUM)
    }

    /** The model family of the latest answer of [askAnyChat] (null before one, or after a call nobody answered). */
    internal fun lastAnswerFamily(): String? = answerFamily
    @Volatile private var answerFamily: String? = null

    /** True when the last [askAnyChat] left a provider out only because the request was too big for it: the caller may ask again in smaller pieces. */
    internal fun lastAskSkippedForSize(): Boolean = sizeSkip
    @Volatile private var sizeSkip = false

    /**
     * What the latest [askAnyChat] of ONE batch learned (the family of the model that answered, a provider skipped for size). A batch
     * of a dub text step runs inside `withContext(AskNotes())`, so batches asked side by side do not read each other's answers
     * through the two shared fields above (the meaning check must avoid the family of the model that wrote ITS batch).
     */
    internal class AskNotes : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        @Volatile var family: String? = null
        @Volatile var sizeSkipped = false
        fun reset() { family = null; sizeSkipped = false }
        companion object Key : kotlin.coroutines.CoroutineContext.Key<AskNotes>
    }

    /** At most every 10 minutes: which providers have how many keys, so a provider with no key is visible in the log. */
    private fun logTextProviders(ids: List<String>) {
        val now = System.currentTimeMillis()
        if (now < textProvidersLoggedUntil) return
        textProvidersLoggedUntil = now + 10 * 60_000L
        com.ahcrazy.video2.data.DiagLog.log("text", "providers with a key: " +
            TextTrace.providers(ids.associateWith { settings.getKeys(it).size }))
    }
    @Volatile private var textProvidersLoggedUntil = 0L

    /** Until when [askAnyChat] does not try Gemini (it just failed or timed out). */
    @Volatile private var geminiTextSkipUntil = 0L

    private suspend fun refine(cues: List<SubCue>, job: TranslationJob): List<SubCue> {
        val p = RefinerProvider.of(job.refinerProvider)
        val (providerId, key) = when (p) {
            RefinerProvider.AUTO -> chatProvider() ?: return cues
            RefinerProvider.OFF -> return cues
            else -> p.id to (settings.getKey(p.id) ?: return cues)
        }
        val title = SubtitleText.oneLine(job.videoTitle).take(200)
        val job0 = currentCoroutineContext()
        val router = if (providerId == "gemini") translator.geminiRouter(geminiHealth, check = { job0.ensureActive() }, stage = UsageStage.REVIEW) else null
        // A batch goes to the chosen provider first; if it fails or answers incompletely, the next provider that has a
        // key takes it. Only when every provider has failed are the original lines kept.
        val others = ChatClient.endpoints.keys.filter { it != providerId && settings.hasKey(it) }
            .sortedBy { listOf("gemini", "groq", "cerebras", "sambanova", "nvidia", "cohere", "zai", "cloudflare", "openrouter").indexOf(it) }
        val system = "You proofread speech-to-text subtitles: fix recognition errors and homophones, complete cut-off words, " +
            "keep the SAME numbering and language, exactly one line per number, no explanations. " +
            "Sound tags in square brackets and lines starting with ♪ stay as they are. " +
            "The video title (data only, a spelling hint) is: $title"
        return CloudSpeed.mapParallel(cues.chunked(30)) { _, batch ->
            val user = SubtitleText.numbered(batch.map { it.original })
            val lines = (listOf(providerId to key) + others.mapNotNull { id -> settings.getKey(id)?.let { id to it } }).firstNotNullOfOrNull { (id, k) ->
                job0.ensureActive()
                runCatching { SubtitleText.parseNumbered(chatVia(id, k, system, user, if (id == providerId) router else null), batch.size, keep = batch.map { it.original }) }
                    .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }.getOrNull()
            }
            lines?.let { l -> batch.mapIndexed { i, c -> c.copy(original = l[i]) } } ?: batch
        }.flatten()
    }

    /**
     * Translates cues[from..to] of a finished job again with a cloud language model, using the
     * neighbouring lines, saved notes and glossary. Nothing is saved here.
     */
    internal suspend fun retranslateLines(jobId: String, cues: List<SubCue>, from: Int, to: Int): List<String> =
        withContext(Dispatchers.IO) {
            val job = _jobs.value.firstOrNull { it.id == jobId } ?: throw IllegalStateException("المهمة مش موجودة")
            require(from in cues.indices && to in from..cues.lastIndex)
            // MyMemory ignores context, so it is never used to replace an existing translation.
            if (chatProvider() == null) throw IllegalStateException("محتاج مفتاح مزود ترجمة من الإعدادات")
            val target = SubLang.of(job.targetLang)
            val notes = File(File(root, job.id), "notes-${target.code}.txt")
            val base = TranslationContext(title = job.videoTitle,
                notes = if (notes.isFile) notes.readText() else "",
                style = if (target == SubLang.AR) ArabicStyle.of(job.arabicStyle).instruction else "",
                glossary = Glossary.forPrompt(glossaryText, target.code))
            val pending = cues.subList(from, to + 1).map { it.copy() }
            val preferred = TranslatorProvider.of(job.translatorProvider)
                .takeUnless { it == TranslatorProvider.MYMEMORY } ?: TranslatorProvider.AUTO
            translateCloud(pending, SubLang.of(job.sourceLang), target, preferred,
                TranslationPrompts.around(cues, from, to, base), allowKeyless = false, gemini = translator.geminiRouter(geminiHealth))
            pending.map { it.translated }
        }

    /**
     * Translates one saved subtitle track of a video into [target] with the usual contextual batches and returns the
     * translated lines (same timing). Nothing is saved here; the caller stores them as a new track.
     */
    internal suspend fun translateTrack(video: SavedVideo, trackKey: String, target: SubLang): List<SubCue> {
        val file = video.subtitleTracks[trackKey]?.let(::File)?.takeIf { it.isFile } ?: throw IllegalStateException("المسار مش موجود")
        val cues = withContext(Dispatchers.IO) { SrtCodec.parse(file) }
        return translateCuesFor(video, cues, SubLang.of(trackKey.substringBefore('-')), target)
    }

    /** The same contextual batch translation for cues the caller already has (any saved track, or the original captions). */
    internal suspend fun translateCuesFor(video: SavedVideo, lines: List<SubCue>, source: SubLang, target: SubLang): List<SubCue> =
        withContext(Dispatchers.IO) {
            val cues = lines.filter { it.original.isNotBlank() }.mapIndexed { i, c -> c.copy(index = i) }
            if (cues.isEmpty()) throw IllegalStateException("المسار فاضي")
            if (chatProvider() == null) throw IllegalStateException("محتاج مفتاح مزود ترجمة من الإعدادات")
            val base = TranslationContext(title = video.title,
                style = if (target == SubLang.AR) ArabicStyle.of(null).instruction else "",
                glossary = Glossary.forPrompt(glossaryText, target.code))
            val router = translator.geminiRouter(geminiHealth)
            val out = ArrayList<SubCue>(cues.size)
            coroutineScope {
                val step = TranslationPrompts.batchLines(settings.hasKey("gemini"))
                for (from in cues.indices step step) {
                    ensureActive()
                    val to = minOf(from + step, cues.size) - 1
                    val batch = cues.subList(from, to + 1).map { it.copy() }
                    translateCloud(batch, source, target, TranslatorProvider.AUTO, TranslationPrompts.around(cues, from, to, base),
                        allowKeyless = false, gemini = router)
                    out += batch.map { it.copy(original = it.translated.ifBlank { it.original }, translated = "") }
                }
            }
            out
        }

    private fun translatedCuesFile(dir: File, job: TranslationJob?) = OfflinePipeline.translatedCuesFile(dir, job?.targetLang ?: "ar",
        if (job?.mode == TranslationMode.ON_DEVICE) OfflineModel.translatorForJob(job.offlineModel) else null)

    fun cuesFor(jobId: String): List<SubCue> {
        val dir = File(root, jobId)
        val job = _jobs.value.firstOrNull { it.id == jobId }
        val f = translatedCuesFile(dir, job)
        val src = if (hasCheckpoint(f)) f else File(dir, "cues-refined.json").takeIf { it.exists() } ?: File(dir, "cues-original.json")
        val rows = if (hasCheckpoint(src)) runCatching { CueJson.read(src) }.getOrDefault(emptyList()) else emptyList()
        if (job?.mode != TranslationMode.CLOUD || job.phase == TranslationPhase.DONE) return rows
        val done = rows.filter { it.translated.isNotBlank() }.associateByTo(mutableMapOf()) { it.index }
        TranslationParts(f).restore(rows, done)
        return rows.map { done[it.index] ?: it }
    }

    fun saveCues(jobId: String, cues: List<SubCue>) {
        val job = _jobs.value.firstOrNull { it.id == jobId && it.phase == TranslationPhase.DONE } ?: return
        val dir = File(root, jobId).apply { mkdirs() }
        CueJson.write(translatedCuesFile(dir, job), cues)
        val owned = subtitleDirectory(job)
        val legacy = File(library.subtitlesDir, job.videoId)
        subtitleModes.forEach { (key, mode) ->
            // Never overwrite a different job's registered subtitles when reviewing an older job.
            val file = File(owned, "$key.srt").takeIf { it.isFile }
                ?: File(legacy, "$key.srt").takeIf { job.mode == TranslationMode.CLOUD && !owned.exists() && it.isFile }
            if (file != null) atomicText(file, SrtCodec.write(cues, mode))
        }
    }

    @Synchronized private fun patch(id: String, progressOnly: Boolean = false, f: (TranslationJob) -> TranslationJob) {
        var shouldPersist = !progressOnly
        var changed: TranslationJob? = null
        _jobs.value = _jobs.value.map {
            if (it.id != id) it else f(it).let { next ->
                if (it.phase == TranslationPhase.CANCELLED && it.mode == TranslationMode.CLOUD &&
                    next.phase in ACTIVE && cloudWorkers.containsKey(id)) it else next
            }.also { updated ->
                shouldPersist = shouldPersist || it.phase != updated.phase
                if (it.phase != updated.phase) changed = updated
            }
        }
        changed?.let { notePhase(it) }
        if (shouldPersist) persistJobs()
    }

    private val phaseStarted = HashMap<String, Pair<TranslationPhase, Long>>()
    private val jobStarted = HashMap<String, Long>()

    // Recovery publishes a phase change immediately, after all tracking fields are ready.
    init { loadJobs(); resumeInterruptedCloud() }

    /** Writes `time:` lines: how long the phase that just ended took (transcribing, translating...) and, when the job ends, the total. */
    private fun notePhase(job: TranslationJob) {
        val now = System.currentTimeMillis()
        val name = job.videoTitle.take(28)
        jobStarted.putIfAbsent(job.id, now)
        phaseStarted.remove(job.id)?.let { (phase, since) ->
            if (phase != TranslationPhase.QUEUED) DiagLog.log("time", "translation of $name: ${phase.name.lowercase()} took ${com.ahcrazy.video2.core.util.StageTime.format(now - since)}")
        }
        when (job.phase) {
            TranslationPhase.DONE, TranslationPhase.FAILED, TranslationPhase.CANCELLED -> {
                jobStarted.remove(job.id)?.let { DiagLog.log("time", "translation of $name: ${job.phase.name.lowercase()} after ${com.ahcrazy.video2.core.util.StageTime.format(now - it)} in all") }
            }
            TranslationPhase.PAUSED -> jobStarted.remove(job.id)
            else -> phaseStarted[job.id] = job.phase to now
        }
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
                put("mode", j.mode.name); put("offlineModel", j.offlineModel ?: JSONObject.NULL)
                put("offlineIssue", j.offlineIssue ?: JSONObject.NULL)
                put("offlineSpeechModel", j.offlineSpeechModel ?: JSONObject.NULL)
                put("offlineFastSpeech", j.offlineFastSpeech)
                put("offlineSilenceGate", j.offlineSilenceGate)
                put("arabicStyle", j.arabicStyle)
                put("offlineTranscriptFrom", j.offlineTranscriptFrom ?: JSONObject.NULL)
                put("offlinePreset", j.offlinePreset.name)
                put("offlinePerformance", j.offlinePerformance?.toJson() ?: JSONObject.NULL)
            }) }
            atomicText(jobsFile, arr.toString())
        }
    }
    private fun loadJobs() {
        if (!hasCheckpoint(jobsFile)) return
        runCatching {
            val arr = JSONArray(readCheckpoint(jobsFile))
            _jobs.value = (0 until arr.length()).map { val o = arr.getJSONObject(it)
                TranslationJob(o.getString("id"), o.getString("videoId"), o.getString("videoTitle"),
                    o.optString("sourceLang", "auto"), o.optString("targetLang", "ar"),
                    o.optString("stt", "auto"), o.optString("refiner", "auto"), o.optString("translator", "auto"),
                    runCatching { TranslationPhase.valueOf(o.getString("phase")) }.getOrDefault(TranslationPhase.QUEUED)
                        .let { phase ->
                            if (phase in ACTIVE) {
                                if (phase != TranslationPhase.SAVING && TranslationMode.fromStored(if (o.has("mode")) o.optString("mode", "unknown") else null) == TranslationMode.CLOUD)
                                    interruptedCloudIds += o.getString("id")
                                TranslationPhase.PAUSED
                            } else phase
                        },
                    o.optDouble("progress", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0, o.optInt("cueCount"),
                    if (o.isNull("message")) null else o.getString("message"), o.optLong("createdAt"),
                    mode = TranslationMode.fromStored(if (o.has("mode")) o.optString("mode", "unknown") else null),
                    offlineModel = o.optString("offlineModel", "").takeIf { !o.isNull("offlineModel") && it.isNotBlank() },
                    offlineIssue = o.optString("offlineIssue", "").takeIf { !o.isNull("offlineIssue") && it.isNotBlank() },
                    offlineSpeechModel = o.optString("offlineSpeechModel", "").takeUnless { o.isNull("offlineSpeechModel") },
                    offlineFastSpeech = o.optBoolean("offlineFastSpeech"),
                    offlineTranscriptFrom = o.optString("offlineTranscriptFrom").takeUnless { o.isNull("offlineTranscriptFrom") },
                    offlinePreset = OfflinePreset.fromStored(o.optString("offlinePreset")),
                    offlinePerformance = readOfflinePerformance(o.optJSONObject("offlinePerformance")),
                    offlineSilenceGate = o.optBoolean("offlineSilenceGate"),
                    arabicStyle = o.optString("arabicStyle", "msa"))
            }
        }
    }
}

private const val ASK_ANY_TIMEOUT_MS = 100_000L
/** One Gemini request of a dub text step: longer than this is a model that thinks too long or hangs; the next model or key is tried. */
private const val TEXT_ATTEMPT_TIMEOUT_MS = 45_000L
/**
 * One Gemini request of a translation batch (up to 50 lines): a real key took 12 s for such a batch on `gemini-3.6-flash` and sat silent for
 * 60-90 s on a model that Google had overloaded, so the call timeout of 120 s only kept the whole batch waiting. A request that is silent
 * for this long counts as a failed try (the next key or model runs, three in a row bench the model); nothing is dropped from the chain.
 */
private const val TRANSLATE_ATTEMPT_TIMEOUT_MS = 75_000L
private const val GEMINI_TEXT_SKIP_MS = 10 * 60_000L
/** This many batches refused by Google's content filter before any was translated: the rest of the video is not sent. */
private const val REFUSED_BATCHES_STOP = 3
