package com.ahcrazy.video2.ui.dubbing

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.dubbing.withSpelledNumbers
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.data.dubbing.DubLanguages
import com.ahcrazy.video2.data.dubbing.DubShorten
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.dubbing.DubVoice
import com.ahcrazy.video2.core.dubbing.DubVoices
import com.ahcrazy.video2.core.dubbing.MAX_DUB_SECONDS
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.QuotaMode
import com.ahcrazy.video2.data.dubbing.GeminiQuotaWait
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.dubbing.AndroidDubEngine
import com.ahcrazy.video2.data.dubbing.DubRenderReport
import com.ahcrazy.video2.data.dubbing.savePartialDub
import com.ahcrazy.video2.data.dubbing.DubSelection
import com.ahcrazy.video2.data.dubbing.DubSource
import com.ahcrazy.video2.data.dubbing.GeminiDubApi
import com.ahcrazy.video2.data.dubbing.GeminiDubMedia
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.data.dubbing.GeminiDubRouter
import com.ahcrazy.video2.data.KeepAlive
import com.ahcrazy.video2.data.dubbing.GeminiDubSession
import com.ahcrazy.video2.data.dubbing.GeminiHttpFailure
import com.ahcrazy.video2.data.dubbing.GeminiQuotaKind
import com.ahcrazy.video2.data.dubbing.GeminiRoutingEvent
import com.ahcrazy.video2.data.dubbing.GeminiStage
import com.ahcrazy.video2.data.dubbing.GeminiTask
import com.ahcrazy.video2.data.dubbing.analyzeGeminiDub
import com.ahcrazy.video2.core.dubbing.SeriesVoices
import com.ahcrazy.video2.core.dubbing.withSeriesVoices
import com.ahcrazy.video2.data.dubbing.auditionDub
import com.ahcrazy.video2.data.dubbing.checkDubSpace
import com.ahcrazy.video2.data.dubbing.loadAzureDubConfig
import com.ahcrazy.video2.data.dubbing.loadAzureSpeechFallbackConfig
import com.ahcrazy.video2.data.dubbing.AzureSpeechFallback
import com.ahcrazy.video2.data.dubbing.AzureDubEngine
import com.ahcrazy.video2.data.dubbing.loadDubSource
import com.ahcrazy.video2.data.dubbing.DubResume
import com.ahcrazy.video2.data.dubbing.GeminiAttempt
import com.ahcrazy.video2.data.dubbing.GeminiRunKind
import com.ahcrazy.video2.data.dubbing.cooldownText
import com.ahcrazy.video2.data.dubbing.withEvent
import com.ahcrazy.video2.data.dubbing.isTransient
import com.ahcrazy.video2.data.dubbing.DubRunState
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.data.dubbing.GeminiKeyInfo
import com.ahcrazy.video2.data.dubbing.TtsProgress
import com.ahcrazy.video2.data.dubbing.TtsScheduler
import com.ahcrazy.video2.data.dubbing.TtsSettings
import com.ahcrazy.video2.data.dubbing.buildTtsLanes
import com.ahcrazy.video2.data.dubbing.geminiKeyInfos
import com.ahcrazy.video2.data.dubbing.GroqDubEngine
import com.ahcrazy.video2.data.dubbing.ChainedSpeechFallback
import com.ahcrazy.video2.data.dubbing.EdgeSpeechFallback
import com.ahcrazy.video2.data.dubbing.EdgeTtsEngine
import com.ahcrazy.video2.data.dubbing.GroqSpeechFallback
import com.ahcrazy.video2.data.dubbing.GeminiSpeechFallback
import com.ahcrazy.video2.data.dubbing.GoogleCloudSpeechFallback
import com.ahcrazy.video2.data.dubbing.OrderedSpeechFallback
import com.ahcrazy.video2.data.dubbing.loadGoogleTtsConfig
import com.ahcrazy.video2.data.dubbing.loadGeminiDubKeys
import com.ahcrazy.video2.data.dubbing.loadGroqDubConfig
import com.ahcrazy.video2.data.dubbing.restoreGeminiDub
import com.ahcrazy.video2.data.dubbing.saveDub
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.UUID

/** About 13 requests a minute per key, comfortably under the free tier's per-minute limits. */
private const val GEMINI_PACE_MS = 4_500L
/** Free-tier speech models allow 3 requests a minute per key (measured), so each parallel lane sends one every ~20 s. */
private const val GEMINI_LANE_PACE_MS = 20_500L

private const val PREFETCH_ROUNDS = 2

private data class TightCueChoice(val line: Int, val answer: CompletableDeferred<Boolean>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DubbingSheet(video: SavedVideo, ar: Boolean, onOpenSettings: () -> Unit,
                          onOpenGeminiSettings: () -> Unit, preferGemini: Boolean = false, autoStart: Boolean = false, onDismiss: () -> Unit) {
    val activity = LocalContext.current as ComponentActivity
    val ctx = activity.applicationContext
    val app = activity.app()
    val library = app.library
    val scope = rememberCoroutineScope()
    var loadVersion by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var sourceVideo by remember { mutableStateOf<SavedVideo?>(null) }
    var source by remember { mutableStateOf<DubSource?>(null) }
    var catalog by remember { mutableStateOf<DubVoices?>(null) }
    var azureConfigured by remember { mutableStateOf(false) }
    var geminiConfigured by remember { mutableStateOf(false) }
    var geminiKeyCount by remember { mutableIntStateOf(0) }
    var groqReady by remember { mutableStateOf(false) }
    var route by remember { mutableStateOf<GeminiRouteInfo?>(null) }
    var keyNote by remember { mutableStateOf<GeminiRoutingEvent.KeySwitched?>(null) }
    var usingGroq by remember { mutableStateOf(false) }
    var groqWait by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableIntStateOf(0) }
    var analysisRestored by remember { mutableStateOf(false) }
    var savedSteps by remember { mutableIntStateOf(0) }
    var overloaded by remember { mutableStateOf<GeminiRoutingEvent.Overloaded?>(null) }
    var forceReanalyze by remember { mutableStateOf(false) }
    var attempts by remember { mutableStateOf<List<GeminiAttempt>>(emptyList()) }
    var lastRun by remember { mutableStateOf<GeminiRunKind?>(null) }
    var extraLangs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var savedLangs by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var geminiPool by remember { mutableStateOf<GeminiKeyPool?>(null) }
    var lanePanel by remember { mutableStateOf<TtsProgress?>(null) }
    var keyInfos by remember { mutableStateOf<List<GeminiKeyInfo>>(emptyList()) }
    fun refreshSaved() { savedSteps = DubResume.forVideo(ctx, video.id).analysisSteps() }
    var geminiKeyError by remember { mutableStateOf<String?>(null) }
    var geminiMedia by remember { mutableStateOf<GeminiDubMedia?>(null) }
    var geminiInputError by remember { mutableStateOf<String?>(null) }
    var geminiSession by remember { mutableStateOf<GeminiDubSession?>(null) }
    var geminiStage by remember { mutableStateOf<GeminiStage?>(null) }
    var geminiApi by remember { mutableStateOf<GeminiDubApi?>(null) }
    var alternates by remember { mutableStateOf<Map<GeminiTask, GeminiDubModel>>(emptyMap()) }
    var waiting by remember { mutableStateOf<GeminiRoutingEvent.Waiting?>(null) }
    var geminiRendering by remember { mutableStateOf(false) }
    var sourceError by remember { mutableStateOf<String?>(null) }
    var androidError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<DubNotice?>(null) }
    var preview by remember { mutableStateOf(DubPreview.IDLE) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<DubProgress?>(null) }
    var renderJob by remember { mutableStateOf<Job?>(null) }
    var tightCue by remember { mutableStateOf<TightCueChoice?>(null) }
    var offlineEngine by remember { mutableStateOf<com.ahcrazy.video2.data.dubbing.SupertonicVoice?>(null) }
    // A dub started earlier (sheet closed, app in the background) is still running: show its progress here.
    val backgroundProgress by com.ahcrazy.video2.data.dubbing.DubBackground.progress.collectAsState()
    val shownProgress = progress ?: backgroundProgress[video.id]?.let { DubProgress(it.done, it.total) }

    fun resetGeminiRouting() {
        geminiApi = null
        geminiPool = null
        waiting = null
        route = null; keyNote = null; usingGroq = false; groqWait = 0
        // Changing which models may be used for future requests doesn't discard finished analysis or manual casting.
        alternates = if (geminiSession == null) emptyMap() else alternates.filterKeys { it != GeminiTask.SPEECH }
    }
    fun reload() {
        previewJob?.cancel()
        notice = null
        geminiSession = null
        geminiStage = null
        analysisRestored = false
        resetGeminiRouting()
        loading = true
        loadVersion++
    }
    LaunchedEffect(video.id, loadVersion) {
        previewJob?.join()
        val current = library.byId(video.id)
        coroutineScope {
            val subs = async { dubResult { loadDubSource(current ?: throw DubFailure(DubIssue.SOURCE_CHANGED)) } }
            val engine = async { dubResult { AndroidDubEngine.use(ctx) { it.catalog() } } }
            val azure = async { dubResult { loadAzureDubConfig(app.settings) }.isSuccess }
            val gemini = async { dubResult { loadGeminiDubKeys(app.settings) } }
            val groq = async { loadGroqDubConfig(app.settings) != null }
            val subtitles = subs.await()
            val captions = subtitles.getOrNull()
            val media = if (current == null || captions == null) null else dubResult {
                withContext(Dispatchers.IO) { GeminiDubMedia.from(current, captions, File(ctx.cacheDir, "dub-hls/${video.id}")) }
            }
            val voices = engine.await()
            sourceVideo = current
            source = captions
            catalog = voices.getOrNull()
            azureConfigured = azure.await()
            val credential = gemini.await()
            geminiConfigured = credential.isSuccess
            geminiKeyCount = credential.getOrNull()?.configs?.size ?: 0
            keyInfos = withContext(Dispatchers.IO) { geminiKeyInfos(ctx, credential.getOrNull()?.slots.orEmpty()) }
            groqReady = groq.await()
            geminiKeyError = credential.exceptionOrNull()?.dubMessage(ar)
            geminiMedia = media?.getOrNull()
            geminiInputError = media?.exceptionOrNull()?.dubMessage(ar)
            sourceError = subtitles.exceptionOrNull()?.dubMessage(ar)
            androidError = voices.exceptionOrNull()?.dubMessage(ar)
            loading = false
            refreshSaved()
            savedLangs = DubLanguages.list(library, video.id).map { it.code to (SubLang.entries.firstOrNull { l -> l.code == it.code }?.nameAr ?: it.code) }
        }
    }
    suspend fun selection(voice: DubVoice, engine: String?): DubSelection = when (voice.provider) {
        DubProvider.ANDROID -> DubSelection.Device(voice, engine)
        DubProvider.AZURE -> DubSelection.Azure(voice, loadAzureDubConfig(app.settings))
        DubProvider.GEMINI -> throw DubFailure(DubIssue.GEMINI_SETUP)
    }
    suspend fun geminiAnalysis(captions: DubSource, options: GeminiOptions, api: GeminiDubApi): GeminiDubSession {
        val media = geminiMedia ?: throw DubFailure(DubIssue.GEMINI_LOCAL)
        val resume = DubResume.forVideo(ctx, video.id)
        val restored = if (geminiSession == null && !forceReanalyze) restoreGeminiDub(resume, captions, media) else null
        val localOnly = com.ahcrazy.video2.data.dubbing.OfflineNow.isFor(video.id) && com.ahcrazy.video2.data.dubbing.SupertonicModel.isReady(ctx)
        if (restored == null) {
            com.ahcrazy.video2.data.CrashTrail.mark(ctx, "speakers: on-device speaker model")
            com.ahcrazy.video2.data.dubbing.SpeakerDiarizer.ensureNotes(ctx, captions, media)
        }
        forceReanalyze = false
        if (restored != null) { analysisRestored = true; geminiSession = restored }
        val existing = geminiSession?.withSource(captions)
        if (localOnly && existing == null && com.ahcrazy.video2.core.dubbing.storedDirection(captions.plan,
                com.ahcrazy.video2.data.dubbing.StoredAnalysisFile.read(com.ahcrazy.video2.data.dubbing.StoredAnalysisFile.forSubtitle(captions.file))) == null) {
            com.ahcrazy.video2.data.DiagLog.log("dub", "local dub: no speaker notes and no on-device speaker result (speaker model ready: ${com.ahcrazy.video2.data.dubbing.SpeakerModel.isReady(ctx)})")
            throw DubFailure(if (com.ahcrazy.video2.data.dubbing.VoiceProcessHealth.crashed) DubIssue.OFFLINE_CRASH else DubIssue.OFFLINE_SETUP)
        }
        val session = existing ?: analyzeGeminiDub(ctx.cacheDir, captions, media, api, options, resume,
            textFallback = { lines ->
                withContext(Dispatchers.IO) {
                    val cues = lines.map { l -> com.ahcrazy.video2.core.model.SubCue(l.number, l.start.toDouble() / com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE,
                        l.end.toDouble() / com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE, l.text) }
                    com.ahcrazy.video2.data.dubbing.StoredAnalysisFile.fromCues((ctx.applicationContext as com.ahcrazy.video2.Video2Application).translations.analyseText(cues))
                }
            }) { stage ->
            withContext(Dispatchers.Main.immediate) { geminiStage = stage }
        }.let { fresh ->
            // A new analysis starts from the voices chosen for earlier episodes of the same show (never over a manual choice).
            if (fresh === restored || fresh === existing) fresh else {
                val learned = withContext(Dispatchers.IO) { SeriesVoices(File(ctx.filesDir, "series-voices.json")).forTitle(video.title) }
                val next = fresh.direction.withSeriesVoices(learned)
                if (next == fresh.direction) fresh else fresh.withDirection(next)
            }
        }.also { geminiSession = it }
        geminiStage = null
        return session
    }
    suspend fun geminiApiFor(options: GeminiOptions): GeminiDubApi {
        return geminiApi ?: run {
            val keys = loadGeminiDubKeys(app.settings)
            // Parked keys are remembered with a short digest of each key (never the key), so a restart doesn't re-hit them.
            // One pool for every stage: a key another stage found exhausted or rejected is skipped here too.
            val health = ctx.getSharedPreferences(GeminiKeyPool.HEALTH_PREFS, Context.MODE_PRIVATE)
            val pool = GeminiKeyPool.forApp(health, keys.slots.zip(keys.configs) { slot, config -> "$slot-${config.fingerprint}" })
            val router = GeminiDubRouter(true, update = { event ->
                withContext(Dispatchers.Main.immediate) {
                    if (event != null && event !is GeminiRoutingEvent.Waiting) attempts = attempts.withEvent(event, System.currentTimeMillis())
                    waiting = event as? GeminiRoutingEvent.Waiting
                    (event as? GeminiRoutingEvent.Waiting)?.takeIf { geminiRendering }?.let { wait ->
                        // Remembered for the dubbing control screen's "waiting for quota" countdown.
                        DubResume.forVideo(ctx, video.id).recordState(DubRunState.WAITING,
                            retryAtMs = wait.untilMs.takeIf { it > 0 } ?: (System.currentTimeMillis() + wait.seconds * 1000L))
                        com.ahcrazy.video2.data.dubbing.DubReminder.schedule(ctx, video.id, video.title,
                            wait.untilMs.takeIf { it > 0 } ?: (System.currentTimeMillis() + wait.seconds * 1000L))
                    }
                    if (event is GeminiRoutingEvent.Overloaded) overloaded = event else if (event is GeminiRoutingEvent.Switched || event is GeminiRoutingEvent.KeySwitched) overloaded = null
                    if (event is GeminiRoutingEvent.Switched) alternates = alternates + (event.task to event.alternate)
                    if (event is GeminiRoutingEvent.KeySwitched) keyNote = event
                }
            }, pool = pool, basePaceMs = GEMINI_PACE_MS,
                route = { task, model, key, count -> withContext(Dispatchers.Main.immediate) { route = GeminiRouteInfo(task, model, key, count) } })
            geminiPool = pool
            GeminiDubApi(keys.configs.first(), router = router, extraConfigs = keys.configs.drop(1), slots = keys.slots).also { geminiApi = it }
        }
    }
    /** Runs the missing speech lines on several (key, model) lanes at once; the in-order render then finds them ready. */
    val partialState = remember { object { var last = -1_000; var job: Job? = null } }
    /** Every so often turns the lines finished so far into a playable, partly dubbed track (best effort, never fails the run). */
    fun maybePartial(selection: DubSelection.Gemini, count: Int, every: Int = 15) {
        if (count - partialState.last < every || partialState.job?.isActive == true) return
        val snapshot = sourceVideo ?: return
        val captions = source ?: return
        partialState.last = count
        partialState.job = scope.launch(Dispatchers.IO) {
            if (savePartialDub(library, snapshot, captions, selection.session, selection.options)) withContext(Dispatchers.Main) { refreshSaved() }
        }
    }
    suspend fun speechPrefetch(selection: DubSelection.Gemini) {
        val opts = selection.options
        val pool = geminiPool ?: return
        val settings = TtsSettings(
            models = listOfNotNull(GeminiDubModel.SPEAK.takeIf { opts.speechFlash }, GeminiDubModel.SPEAK_LITE.takeIf { opts.speechLite }, GeminiDubModel.SPEAK_31.takeIf { opts.speech31 }, GeminiDubModel.SPEAK_25.takeIf { opts.speech25 }),
            maxLanes = opts.parallelLanes, mixModels = opts.mixModels)
        // Keys that a key test showed to be from one Google project share a quota and count as one lane per model.
        val projects = withContext(Dispatchers.IO) { geminiKeyInfos(ctx, loadGeminiDubKeys(app.settings).slots) }.map { it.project }
        val lanes = buildTtsLanes(selection.api.keyCount, settings) { projects.getOrNull(it) }
        if (lanes.size < 2) return
        val scheduler = TtsScheduler(lanes, settings, paceMs = GEMINI_LANE_PACE_MS,
            park = { lane, until -> pool.parkLane(lane.key, lane.model.id, until) },
            parked = { lane -> !pool.isLaneAvailable(lane.key, lane.model.id) },
            projectOf = { projects.getOrNull(it) })
        val resume = DubResume.forVideo(ctx, video.id)
        try {
            // Lines that failed or never reached a lane (a split batch, a lane that died) are tried again on every key and
            // model that is still usable, in parallel, instead of being left to the one-by-one pass that follows.
            repeat(PREFETCH_ROUNDS) {
                val outcome = selection.session.prefetchSpeech(selection.api, opts, scheduler) { p ->
                    withContext(Dispatchers.Main.immediate) {
                        lanePanel = p
                        progress = DubProgress(p.done, p.total)
                        com.ahcrazy.video2.data.dubbing.DubBackground.report(video.id, p.done, p.total)
                        maybePartial(selection, p.done)
                    }
                    withContext(Dispatchers.IO) { resume.recordState(DubRunState.RUNNING) }
                } ?: return@repeat
                if (outcome.done.isEmpty() || (outcome.failed.isEmpty() && outcome.leftover.isEmpty())) return
            }
        } finally { lanePanel = null }
    }
    suspend fun geminiSelection(captions: DubSource, requested: GeminiOptions, otherLanguage: String? = null): DubSelection {
        val offlineNow = com.ahcrazy.video2.data.dubbing.OfflineNow.isFor(video.id) && com.ahcrazy.video2.data.dubbing.SupertonicModel.isReady(ctx)
        // "Continue with the phone's voices": never wait for Gemini quota, hand the lines Gemini cannot speak to the offline voices.
        val options = if (offlineNow) requested.copy(quotaMode = QuotaMode.SWITCH) else requested
        if (!options.consented) throw DubFailure(DubIssue.GEMINI_CONSENT)
        val media = geminiMedia ?: throw DubFailure(DubIssue.GEMINI_LOCAL)
        keyNote = null; usingGroq = false; groqWait = 0
        val api = geminiApiFor(options)
        val resume = DubResume.forVideo(ctx, video.id)
        val session = geminiAnalysis(captions, options, api)
        session.startRender(options)
        if (offlineNow) {
            com.ahcrazy.video2.data.CrashTrail.mark(ctx, "offline voice test (safety level ${com.ahcrazy.video2.data.dubbing.SupertonicSafety.level(ctx)})")
            // Local dub: one short test line proves the offline voices load here before anything else is spent on the dub.
            withContext(Dispatchers.Default) {
                val tmp = File.createTempFile("kadr-offline-test-", ".wav", ctx.cacheDir)
                try {
                    com.ahcrazy.video2.data.dubbing.SupertonicRemote(ctx).use { e ->
                        e.speak(com.ahcrazy.video2.data.dubbing.SupertonicText.prepare("مرحبا بكم", "ar"), "M1", tmp)
                    }
                    if (tmp.length() < 1000) error("empty test audio")
                } catch (e: CancellationException) { throw e }
                catch (e: Throwable) {
                    com.ahcrazy.video2.data.DiagLog.log("dub", "offline voice test failed", e)
                    if (e is DubFailure) throw e
                    throw DubFailure(DubIssue.OFFLINE_SETUP)
                } finally { tmp.delete() }
            }
            com.ahcrazy.video2.data.CrashTrail.mark(ctx, "offline voice test passed")
            session.moveAllToBackup(options)
            com.ahcrazy.video2.data.DiagLog.log("dub", "local dub: all speakers on the phone voices, no Gemini requests")
        }
        // Smart quota planner: the speakers who say the least go to the backup voices if today's Gemini quota cannot cover them all.
        if (!offlineNow) runCatching {
            val keys = withContext(Dispatchers.IO) { geminiKeyInfos(ctx, loadGeminiDubKeys(app.settings).slots) }.map { it.project }
            val models = listOfNotNull(GeminiDubModel.SPEAK.takeIf { options.speechFlash }, GeminiDubModel.SPEAK_LITE.takeIf { options.speechLite },
                GeminiDubModel.SPEAK_31.takeIf { options.speech31 }, GeminiDubModel.SPEAK_25.takeIf { options.speech25 })
            val lanes = buildTtsLanes(api.keyCount, TtsSettings(models = models, maxLanes = options.parallelLanes)) { keys.getOrNull(it) }
            session.planQuota(options, lanes.size * com.ahcrazy.video2.core.dubbing.GEMINI_REQUESTS_PER_LANE_PER_DAY)
        }
        resumed = 0
        withContext(Dispatchers.IO) {
            session.recordPlan(options)
            resume.recordState(DubRunState.RUNNING)
        }
        val groqFallback = if (offlineNow) null else loadGroqDubConfig(app.settings)?.let { groq ->
            GroqSpeechFallback(GroqDubEngine(groq, waiting = { seconds -> withContext(Dispatchers.Main.immediate) { groqWait = seconds } })) {
                withContext(Dispatchers.Main.immediate) { usingGroq = true }
            }
        }
        val googleFallback = if (offlineNow) null else loadGoogleTtsConfig(app.settings)?.let { google ->
            GoogleCloudSpeechFallback(google) { withContext(Dispatchers.Main.immediate) { usingGroq = true } }
        }
        val azureFallback = if (offlineNow) null else loadAzureSpeechFallbackConfig(app.settings)?.let { azure ->
            AzureSpeechFallback(AzureDubEngine(azure), usage = com.ahcrazy.video2.data.dubbing.AzureCharCounter(ctx.getSharedPreferences("azure-usage", Context.MODE_PRIVATE))) { withContext(Dispatchers.Main.immediate) { usingGroq = true } }
        }
        // Backup order when Gemini's quota is spent: Azure (official Egyptian Arabic male/female voices, 0.5M free characters a
        // month) first, then Groq, then Google Cloud TTS, then Edge (no key) and last the phone's own voice. A speaker keeps
        // the engine that spoke their first line.
        val paid = listOfNotNull(azureFallback?.let { "Azure" to it }, groqFallback?.let { "Groq" to it }, googleFallback?.let { "Google" to it })
        val firstFallback: GeminiSpeechFallback? = when (paid.size) { 0 -> null; 1 -> paid.first().second; else -> OrderedSpeechFallback(paid) }
        // The keyed engines above (if set up) come first, then Edge neural voices (no key, unofficial), so a dub never stops for lack of a voice.
        // The downloaded offline voices (if any) work with no internet and no quota.
        val offline = if (!com.ahcrazy.video2.data.dubbing.SupertonicModel.isReady(ctx)) null else
            com.ahcrazy.video2.data.dubbing.SupertonicSpeechFallback(com.ahcrazy.video2.data.dubbing.SupertonicRemote(ctx).also { offlineEngine?.close(); offlineEngine = it }) {
                withContext(Dispatchers.Main.immediate) { usingGroq = true }
            }
        val fallback = ChainedSpeechFallback(firstFallback, EdgeSpeechFallback(EdgeTtsEngine(ctx.cacheDir)) {
            withContext(Dispatchers.Main.immediate) { usingGroq = true }
        }, offline = offline, offlineFirst = ctx.getSharedPreferences("offline-voices", Context.MODE_PRIVATE).getBoolean("first", false),
            offlineOnly = offlineNow)
        val deviceVoice = catalog?.let { c ->
            val lang = if (options.egyptianArabic) "ar" else (options.language ?: "ar").substringBefore('-').lowercase()
            val tag = c.dialects(lang).let { tags -> if ("ar-EG" in tags) "ar-EG" else tags.firstOrNull() }
            tag?.let { c.forDialect(it).firstOrNull { v -> !v.needsDownload && !v.network } }
        }
        // "Wait and retry Gemini" instead of switching voices: sleeps (with a countdown and a reminder alarm) and then the same line is asked again.
        val quotaWait = if (options.quotaMode != QuotaMode.WAIT) null else GeminiQuotaWait { minutes ->
            val soonest = geminiPool?.soonestRetryMs(GeminiTask.SPEECH)
            val limit = minutes * 60_000L
            val ms = if (soonest != null && soonest < limit) soonest + 1_000L else limit
            val until = System.currentTimeMillis() + ms
            withContext(Dispatchers.Main.immediate) {
                waiting = GeminiRoutingEvent.Waiting(GeminiTask.SPEECH, GeminiDubModel.SPEAK, ((ms + 999) / 1000).toInt(), 0, geminiKeyCount.coerceAtLeast(1), until)
            }
            withContext(Dispatchers.IO) { resume.recordState(DubRunState.WAITING, retryAtMs = until) }
            com.ahcrazy.video2.data.dubbing.DubReminder.schedule(ctx, video.id, video.title, until)
            try { delay(ms) } finally { withContext(NonCancellable + Dispatchers.Main.immediate) { waiting = null } }
            withContext(Dispatchers.IO) { resume.recordState(DubRunState.RUNNING) }
            ms
        }
        // The backup voices are Arabic voices: for another language a line Gemini cannot speak is left unspoken instead.
        if (otherLanguage != null && otherLanguage != "ar") return DubSelection.Gemini(session, api, options, null, null, null, quotaWait)
        return DubSelection.Gemini(session, api, options, fallback, deviceVoice, catalog?.preferredEngine, quotaWait)
    }
    DisposableEffect(activity) {
        val lifecycle = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                // A running dub is NOT cancelled here: it lives in DubBackground and the foreground service keeps it going.
                previewJob?.cancel()
            }
        }
        activity.lifecycle.addObserver(lifecycle)
        onDispose { activity.lifecycle.removeObserver(lifecycle) }
    }

    val systemSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reload() }
    fun openSettings(install: Boolean) {
        previewJob?.cancel()
        if (install) catalog?.preferredEngine?.let { pkg ->
            try {
                systemSettings.launch(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(pkg))
                return
            } catch (_: ActivityNotFoundException) { /* Not all engines expose a data installer. */ }
            catch (_: SecurityException) { /* Open the system settings instead. */ }
        }
        try {
            systemSettings.launch(Intent("com.android.settings.TTS_SETTINGS"))
        } catch (_: ActivityNotFoundException) {
            notice = DubNotice(if (ar) "افتح إعدادات الموبايل وابحث عن «تحويل النص إلى كلام»." else "Search phone settings for ‘Text-to-speech output’.")
        } catch (_: SecurityException) {
            notice = DubNotice(if (ar) "افتح إعدادات الموبايل وابحث عن «تحويل النص إلى كلام»." else "Search phone settings for ‘Text-to-speech output’.")
        }
    }

    fun errorNotice(error: Exception): DubNotice {
        com.ahcrazy.video2.data.DiagLog.log("dub", "stopped", error)
        val stage = geminiStage?.label(ar) ?: when ((error as? GeminiHttpFailure)?.model) {
            GeminiDubModel.SPEAK, GeminiDubModel.SPEAK_LITE, GeminiDubModel.SPEAK_31, GeminiDubModel.SPEAK_25 -> GeminiTask.SPEECH.label(ar)
            else -> null
        }
        val pool = geminiPool
        val cooling = if (pool != null && error is GeminiHttpFailure && (error.issue == DubIssue.GEMINI_LIMIT || error.isTransient()))
            cooldownText(GeminiTask.values().mapNotNull { pool.soonestRetryMs(it) }.minOrNull(), ar).takeIf { it.isNotEmpty() } else null
        return DubNotice(listOfNotNull(stage, error.dubMessage(ar), cooling).joinToString("\n"), failed = true)
    }

    fun startPreview(pick: suspend (DubSource) -> DubSelection) {
        val sampleSource = source ?: return
        if (loading || preview != DubPreview.IDLE || progress != null) return
        notice = null
        preview = DubPreview.PREPARING
        previewJob = scope.launch {
            val sample = File(ctx.cacheDir, "kadr-preview-${UUID.randomUUID()}.wav")
            try {
                auditionDub(ctx, sampleSource, pick(sampleSource), sample)
                preview = DubPreview.PLAYING
                playPreview(ctx, sample)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = errorNotice(e) }
            finally { sample.delete(); preview = DubPreview.IDLE; geminiStage = null; waiting = null; overloaded = null; refreshSaved() }
        }
    }

    /** Resume / "retry skipped scenes": runs only the analysis (finished parts and scenes are reused) and shows what happened. */
    fun startGeminiAnalysis(options: GeminiOptions, retrySkipped: Boolean) {
        val captions = source ?: return
        if (loading || preview != DubPreview.IDLE || progress != null) return
        notice = null
        lastRun = if (retrySkipped) GeminiRunKind.RETRY_SKIPPED else GeminiRunKind.RESUME
        attempts = emptyList()
        preview = DubPreview.PREPARING
        previewJob = scope.launch {
            try {
                if (!options.consented) throw DubFailure(DubIssue.GEMINI_CONSENT)
                if (retrySkipped) { geminiSession = null; analysisRestored = false; forceReanalyze = true }
                val api = geminiApiFor(options)
                val session = geminiAnalysis(captions, options, api)
                val skipped = session.direction.skippedScenes
                lastRun = null
                notice = DubNotice(when {
                    skipped > 0 && ar -> "اكتمل التحليل، و$skipped مشهد لسه ما اتحلّلش. اضغط «أعد محاولة المشاهد المتخطاة»."
                    skipped > 0 -> "Analysis finished, but $skipped scenes are still unanalysed. Tap “Retry skipped scenes”."
                    ar -> "اكتمل التحليل. دلوقتي اضغط «ابدأ الدبلجة» أو «حلّل المقطع واسمع معاينة»."
                    else -> "Analysis finished. Tap “Start dubbing” or “Analyze clip and hear preview”."
                })
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = errorNotice(e) }
            finally { preview = DubPreview.IDLE; geminiStage = null; waiting = null; overloaded = null; refreshSaved() }
        }
    }

    fun startSave(gemini: Boolean = false, extraPick: (suspend (DubSource, String) -> DubSelection)? = null, pick: suspend (DubSource) -> DubSelection) {
        val snapshot = sourceVideo ?: return
        val loadedCaptions = source ?: return
        if (loading || progress != null || com.ahcrazy.video2.data.dubbing.DubBackground.isRunning(video.id) || (gemini && preview != DubPreview.IDLE)) return
        val pending = previewJob
        pending?.cancel()
        notice = null
        progress = DubProgress(0, loadedCaptions.plan.lines.size)
        geminiRendering = gemini
        val log = if (gemini) DubResume.forVideo(ctx, video.id) else null
        val keepKey = "dub:${video.id}"
        KeepAlive.acquire(ctx, keepKey, if (ar) "جارٍ توليد الدبلجة في الخلفية" else "Generating the dub in the background")
        // If Android kills the app mid-dub, this alarm wakes a fresh process that offers to carry on.
        com.ahcrazy.video2.data.dubbing.DubWatchdog.arm(ctx, video.id, video.title)
        renderJob = com.ahcrazy.video2.data.dubbing.DubBackground.start(video.id) {
            try {
                pending?.join()
                // Lines that cannot be spoken in their slot are reworded shorter first (the subtitles are untouched).
                val localOnly = gemini && com.ahcrazy.video2.data.dubbing.OfflineNow.isFor(video.id) && com.ahcrazy.video2.data.dubbing.SupertonicModel.isReady(ctx)
                com.ahcrazy.video2.data.CrashTrail.mark(ctx, "dub stage: script pass (local only: $localOnly)")
                val scriptOn = app.settings.dubScript.first(); val checkOn = app.settings.dubMeaningCheck.first()
                val origTrack = video.subtitleFiles["orig"]?.let(::File)
                // A language model that never answers (all keys resting, no internet) must not hold the dub: after a few minutes the saved wording is used.
                val scripted = ((if (localOnly) null else kotlinx.coroutines.withTimeoutOrNull(WORDING_STEP_TIMEOUT_MS) {
                    com.ahcrazy.video2.data.dubbing.DubScriptPass.apply(ctx, app.translations, video.id, loadedCaptions, loadedCaptions.plan, origTrack, scriptOn, checkOn, background = app.translations.dubBackground(video.id, video.title, loadedCaptions.language ?: "ar"))
                }) ?: com.ahcrazy.video2.data.dubbing.DubScriptPass.apply(ctx, app.translations, video.id, loadedCaptions, loadedCaptions.plan, origTrack, scriptOn, checkOn, cacheOnly = true, background = app.translations.dubBackground(video.id, video.title, loadedCaptions.language ?: "ar"))
                // No language model in a fully local dub to write numbers out: do it here so the lengths below are the spoken lengths.
                ).let { if (localOnly) it.withSpelledNumbers(loadedCaptions.language) else it }
                com.ahcrazy.video2.data.CrashTrail.mark(ctx, "dub stage: shorten")
                val shortened = (if (localOnly) null else kotlinx.coroutines.withTimeoutOrNull(WORDING_STEP_TIMEOUT_MS) {
                    com.ahcrazy.video2.data.dubbing.DubShorten.apply(ctx, app.translations, video.id, loadedCaptions, scripted)
                }) ?: com.ahcrazy.video2.data.dubbing.DubShorten.apply(ctx, app.translations, video.id, loadedCaptions, scripted, cacheOnly = true)
                val captions = loadedCaptions.copy(plan = shortened)
                com.ahcrazy.video2.data.CrashTrail.mark(ctx, "dub stage: voices (analysis, then voice test)")
                // Fail before spending analysis quota if the complete output would not fit.
                withContext(Dispatchers.IO) { checkDubSpace(library.dubsDir, captions.plan) }
                val chosen = pick(captions)
                if (chosen is DubSelection.Gemini) {
                    partialState.last = 0
                    // Acting directions per scene before any voice runs (offline: only the ones saved earlier).
                    if (app.settings.dubDirector.first()) try {
                        withContext(Dispatchers.IO) { chosen.session.directLines(ctx, app.translations, video.id, chosen.options, cacheOnly = localOnly) }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { com.ahcrazy.video2.data.DiagLog.log("dub", "director notes failed", e) }
                    maybePartial(chosen, 15) // lines saved by an earlier run are playable right away
                    if (!localOnly) speechPrefetch(chosen)
                    // Dubbing director: bad lines (silent, cut off, too short) are redone within a small request budget.
                    if (!localOnly) try { withContext(Dispatchers.IO) { chosen.session.directorReview(chosen.api, chosen.options, DIRECTOR_REDO_BUDGET, DIRECTOR_TONE_BUDGET) } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { com.ahcrazy.video2.data.DiagLog.log("dub", "director review failed", e) }
                    partialState.last = 0
                }
                val cinematicOn = app.settings.cinematicEffects.first()
                suspend fun render() = saveDub(ctx, library, snapshot, captions, chosen, onUnfittable = { true }, progress = { done, total ->
                    if (log != null) withContext(Dispatchers.IO) { log.recordState(DubRunState.RUNNING) }
                    withContext(Dispatchers.Main.immediate) {
                        progress = DubProgress(done, total)
                        com.ahcrazy.video2.data.dubbing.DubBackground.report(video.id, done, total)
                        resumed = geminiSession?.resumedLines ?: 0
                        (chosen as? DubSelection.Gemini)?.let { maybePartial(it, done, 30) }
                    }
                }, cinematic = cinematicOn)
                com.ahcrazy.video2.data.CrashTrail.mark(ctx, "dub stage: rendering")
                var report = render()
                // Automatic review after dubbing: lines no engine could speak are asked for once more after the per-minute
                // limits pass. Finished lines are saved, so only the missing ones cost a request.
                if (chosen is DubSelection.Gemini && report.unspoken.isNotEmpty()) {
                    val missing = report.unspoken.size
                    notice = DubNotice(if (ar) "مراجعة تلقائية: $missing سطر ما اتنطقوش، هنعيد المحاولة بعد دقيقة…"
                        else "Automatic review: $missing lines were not spoken; retrying them in a minute…")
                    delay(AUTO_REPAIR_WAIT_MS)
                    // A failed second pass must not lose the dub the first pass already saved.
                    report = try { render() } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { com.ahcrazy.video2.data.DiagLog.log("dub", "automatic repair pass failed", e); report }
                }
                withContext(Dispatchers.IO) { log?.recordState(DubRunState.DONE, skipped = report.skipped + report.unspoken) }
                com.ahcrazy.video2.data.dubbing.DubReminder.cancel(ctx, video.id)
                geminiSession?.direction?.let { dir ->
                    withContext(Dispatchers.IO) { runCatching { SeriesVoices(File(ctx.filesDir, "series-voices.json")).learn(video.title, dir) } }
                }
                com.ahcrazy.video2.data.JobNotifier.dubFinished(ctx, video, report.skipped.size + report.unspoken.size)
                notice = DubNotice(report.savedMessage(ar))
                if (gemini && extraPick != null && extraLangs.isNotEmpty()) {
                    val main = loadedCaptions.language ?: "main"
                    DubLanguages.keep(library, snapshot, main)
                    val failed = mutableListOf<String>()
                    for (code in extraLangs.toList()) {
                        val lang = SubLang.of(code)
                        try {
                            notice = DubNotice(if (ar) "ترجمة ${lang.nameAr}…" else "Translating to ${lang.englishName}…")
                            val origin = snapshot.subtitleFiles["orig"]?.let(::File)?.takeIf(File::isFile) ?: throw DubFailure(DubIssue.NO_SUBTITLES)
                            val cues = app.translations.translateCuesFor(snapshot, withContext(Dispatchers.IO) { SrtCodec.parse(origin) }, SubLang.AUTO, lang)
                            val extra = withContext(Dispatchers.IO) {
                                val file = File(File(library.subtitlesDir, snapshot.id), "dub-langs/$code.srt").apply { parentFile?.mkdirs() }
                                file.writeText(SrtCodec.write(cues, "original"))
                                val plan = planDub(SrtCodec.parse(file), loadedCaptions.plan.frames.toDouble() / DUB_SAMPLE_RATE)
                                DubSource(plan, code, true, file, file.length(), file.lastModified())
                            }
                            source = extra; geminiSession = null; analysisRestored = false
                            progress = DubProgress(0, extra.plan.lines.size)
                            notice = DubNotice(if (ar) "دبلجة ${lang.nameAr}…" else "Dubbing in ${lang.englishName}…")
                            val chosenExtra = extraPick(withContext(Dispatchers.IO) { DubShorten.apply(ctx, app.translations, snapshot.id, extra, extra.plan) }
                                .let { extra.copy(plan = it) }.also { source = it }, code)
                            val sourceNow = source ?: extra
                            saveDub(ctx, library, snapshot, sourceNow, chosenExtra, onUnfittable = { true }, progress = { done, total ->
                                withContext(Dispatchers.Main.immediate) { progress = DubProgress(done, total) }
                            }, cinematic = cinematicOn)
                            DubLanguages.keep(library, snapshot, code)
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { com.ahcrazy.video2.data.DiagLog.log("dub", "extra language $code failed", e); failed += lang.nameAr }
                    }
                    source = loadedCaptions; geminiSession = null; analysisRestored = false
                    DubLanguages.activate(library, snapshot, main)
                    savedLangs = DubLanguages.list(library, snapshot.id).map { it.code to (SubLang.entries.firstOrNull { l -> l.code == it.code }?.nameAr ?: it.code) }
                    notice = DubNotice((if (ar) "خلصت الدبلجة بكل اللغات. اللغة الأساسية شغّالة، وتقدر تبدّل من «دبلجات محفوظة»." else "All languages are dubbed. The main language is active; switch under ‘Saved dubs’.") +
                        if (failed.isNotEmpty()) (if (ar) "\nمقدرتش أكمل: ${failed.joinToString()}" else "\nCould not finish: ${failed.joinToString()}") else "",
                        failed = failed.isNotEmpty())
                }
                // "Dub the whole series": carry straight on with the next video of the queue.
                if (gemini) com.ahcrazy.video2.data.dubbing.DubAutoResume.advance(ctx)
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { log?.recordState(DubRunState.PAUSED) }
                notice = DubNotice(if (ar) "توليد الدبلجة اتوقف." else "Dubbing stopped.")
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { log?.recordState(DubRunState.FAILED, (e as? DubFailure)?.issue?.name) }
                notice = errorNotice(e)
                // Nobody may be looking at the sheet: say it in a notification too (shown only when the app is not on screen).
                com.ahcrazy.video2.data.JobNotifier.dubStopped(ctx, snapshot, notice?.text.orEmpty())
            }
            finally {
                // Frees the offline model's memory (about 400 MB) once the dub is over.
                offlineEngine?.close(); offlineEngine = null
                KeepAlive.release(ctx, keepKey)
                com.ahcrazy.video2.data.dubbing.DubWatchdog.disarm(ctx, video.id)
                progress = null; geminiRendering = false; geminiStage = null; waiting = null; overloaded = null; refreshSaved()
            }
        }
    }

    // Review studio: hear or redo a single line (costs one speech request only when that line isn't saved yet).
    val studio = geminiSession?.let { session ->
        LineStudio(
            saved = { options, line -> session.speechSaved(options, line) },
            canRegenerate = session::canRegenerate,
            play = { options, line, regenerate, onPlaying ->
                if (!options.consented) throw DubFailure(DubIssue.GEMINI_CONSENT)
                val api = geminiApiFor(options)
                val out = File(ctx.cacheDir, "kadr-line-${UUID.randomUUID()}.wav")
                try {
                    withContext(Dispatchers.IO) {
                        if (regenerate) session.forgetSpeech(options, line)
                        if (session.storedSpeech(options, line, out) == null) session.studioSpeak(api, options, line, out)
                    }
                    onPlaying()
                    playPreview(ctx, out)
                } finally { withContext(NonCancellable + Dispatchers.IO) { out.delete() }; withContext(NonCancellable) { refreshSaved() } }
            })
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = V2.Card,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        DubbingPanel(video.title, ar, DubbingPanelState(source, catalog, loading, listOfNotNull(sourceError),
            preview, shownProgress, notice, azureConfigured, androidError,
            GeminiPanelState(geminiConfigured, geminiInputError, geminiSession?.direction, geminiStage, geminiKeyError, alternates, waiting,
                route, keyNote, usingGroq, groqWait, resumed, analysisRestored, geminiKeyCount, groqReady, savedSteps, overloaded,
                attempts, lastRun != null && notice?.failed == true, lanePanel, keyInfos, studio)),
            onPreview = { voice ->
                val engine = catalog?.preferredEngine
                startPreview { selection(voice, engine) }
            },
            onStopPreview = { previewJob?.cancel() },
            onSave = { voice ->
                val engine = catalog?.preferredEngine
                startSave { selection(voice, engine) }
            },
            onCancelSave = { renderJob?.cancel(); com.ahcrazy.video2.data.dubbing.DubBackground.cancel(video.id) },
            onChoiceChanged = { previewJob?.cancel(); notice = null },
            onRefresh = ::reload,
            onSettings = { openSettings(false) }, onInstall = { openSettings(true) },
            onAzureSettings = onOpenSettings, onGeminiSettings = onOpenGeminiSettings,
            onGeminiPreview = { options -> lastRun = GeminiRunKind.PREVIEW; attempts = emptyList(); startPreview { geminiSelection(it, options) } },
            onGeminiSave = { options -> lastRun = GeminiRunKind.SAVE; attempts = emptyList()
                com.ahcrazy.video2.data.dubbing.HeadlessOptions.save(ctx, options)
                startSave(gemini = true, extraPick = { src, code -> geminiSelection(src, options.copy(egyptianArabic = false), code) }) { geminiSelection(it, options) } },
            onGeminiResume = { options -> startGeminiAnalysis(options, retrySkipped = false) },
            onGeminiRetrySkipped = { options -> startGeminiAnalysis(options, retrySkipped = true) },
            onGeminiRetryNow = { options -> when (lastRun) {
                GeminiRunKind.PREVIEW -> startPreview { geminiSelection(it, options) }
                GeminiRunKind.SAVE -> startSave(gemini = true) { geminiSelection(it, options) }
                GeminiRunKind.RETRY_SKIPPED -> startGeminiAnalysis(options, retrySkipped = true)
                else -> startGeminiAnalysis(options, retrySkipped = false)
            } },
            onGeminiDirection = { direction -> geminiSession = geminiSession?.withDirection(direction); notice = null },
            onGeminiFallbackChange = ::resetGeminiRouting,
            initialProvider = if (preferGemini) DubProvider.GEMINI else DubProvider.ANDROID,
            autoStart = autoStart,
            multi = MultiLangState(
                choices = SubLang.entries.filter { it != SubLang.AUTO && it.code != source?.language?.substringBefore('-') }.map { it.code to (if (ar) it.nameAr else it.englishName) },
                selected = extraLangs, onToggle = { c -> extraLangs = if (c in extraLangs) extraLangs - c else extraLangs + c },
                saved = savedLangs, onUse = { c -> scope.launch { sourceVideo?.let { v ->
                    notice = DubNotice(if (DubLanguages.activate(library, v, c)) (if (ar) "اتفعّلت الدبلجة دي للفيديو." else "That dub is now active.")
                        else (if (ar) "ما قدرتش أفعّل الدبلجة دي." else "Could not activate that dub."), failed = false) } } }))
        tightCue?.let { choice -> TightCueDialog(ar, choice.line) { choice.answer.complete(it) } }
    }
}

@Composable
internal fun TightCueDialog(ar: Boolean, line: Int, onDecision: (Boolean) -> Unit) {
    AlertDialog(onDismissRequest = { onDecision(false) },
        title = { Text(if (ar) "السطر $line أطول من وقته" else "Cue $line is too long") },
        text = { Text(if (ar) "الصوت مش هيدخل حتى بعد استغلال الفراغ. تقدر تكمّل وتسيب السطور اللي مش هتدخل من غير دبلجة. توقيت باقي السطور وكلام الترجمة مش هيتغيّروا."
            else "Even with the nearby gap, the speech won't fit. You can continue and leave unfittable cues undubbed. Other cue timings and saved subtitles won't change.") },
        confirmButton = { TextButton(onClick = { onDecision(true) }) { Text(if (ar) "كمّل وتخطّى" else "Continue and skip") } },
        dismissButton = { TextButton(onClick = { onDecision(false) }) { Text(if (ar) "وقّف" else "Stop") } })
}

private fun DubRenderReport.savedMessage(ar: Boolean): String {
    if (unspoken.isNotEmpty()) {
        val n = unspoken.take(8).joinToString(", ") + if (unspoken.size > 8) "…" else ""
        val why = reasons.entries.sortedByDescending { it.value }.take(3).joinToString("\n") { "• ${it.value} سطر: ${it.key.take(160)}" }
        return if (ar) "الدبلجة اتحفظت، بس ${unspoken.size} سطر محدّش من المحرّكات قدر ينطقه ($n). اضغط «كمّل» تاني وهيحاول السطور دي بس.\nالسبب:\n$why"
            else "Dub saved, but no engine could speak ${unspoken.size} lines ($n). Press continue to retry only those.\nWhy:\n$why"
    }
    if (skipped.isEmpty()) return if (ar) "الدبلجة اتحفظت. ارجع للمكتبة وشغّل الفيديو." else "Dub saved. Play the video from your library."
    val numbers = skipped.take(8).joinToString(", ") + if (skipped.size > 8) "…" else ""
    return if (ar) "الدبلجة اتحفظت، و${skipped.size} سطر ما دخلوش في وقتهم فسابهم بصوتهم الأصلي: $numbers."
        else "Dub saved. ${skipped.size} cues did not fit their time and keep their original audio: $numbers."
}

private suspend fun playPreview(context: Context, file: File) {
    val ended = CompletableDeferred<Boolean>()
    val player = ExoPlayer.Builder(context).setAudioAttributes(AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true).build()
    try {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) ended.complete(true)
            }
            override fun onPlayerError(error: PlaybackException) { ended.complete(false) }
        })
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.play()
        if (withTimeoutOrNull(25_000) { ended.await() } != true) throw DubFailure(DubIssue.AUDIO_FORMAT)
    } finally { player.release() }
}

private suspend fun <T> dubResult(action: suspend () -> T): Result<T> = try { Result.success(action()) }
catch (e: CancellationException) { throw e }
catch (e: Exception) { Result.failure(e) }

internal fun Throwable.dubMessage(ar: Boolean): String {
    val failure = this as? DubFailure
    val text = when (failure?.issue) {
        DubIssue.NO_SUBTITLES -> if (ar) "الفيديو محتاج ترجمة محفوظة أو نص أصلي محفوظ (SRT) الأول." else "This video needs a saved subtitle file (SRT) first."
        DubIssue.TIMING -> if (ar) "فيه توقيت غير صالح في ملف الـSRT." else "The subtitle file has an invalid timestamp."
        DubIssue.TOO_LARGE -> if (ar) "الملف أكبر من حدود الدبلجة على الجهاز: ${MAX_DUB_SECONDS / 3600} ساعة، و25 ألف سطر، و8 ميجابايت للـSRT."
            else "This file exceeds an on-device dubbing limit: ${MAX_DUB_SECONDS / 3600} hours, 25,000 cues or an 8 MiB SRT."
        DubIssue.NO_ENGINE -> if (ar) "محرّك النطق ما اشتغلش. راجع إعدادات النطق وحدّث القائمة." else "The speech engine didn't initialize. Check speech settings and refresh."
        DubIssue.VOICE_CHANGED -> if (ar) "الصوت المختار بقى مش متاح. حدّث القائمة وجرّب المعاينة تاني." else "The selected voice is no longer available. Refresh the list and preview again."
        DubIssue.NEEDS_DOWNLOAD -> if (ar) "نزّل بيانات الصوت من إعدادات النطق وارجع حدّث القائمة." else "Download the voice data in speech settings, then refresh."
        DubIssue.NEEDS_NETWORK -> if (ar) "المحرّك طلب اتصال بالإنترنت أو الاتصال فشل. جرّب صوت على الجهاز." else "The engine needed a network connection or lost it. Try an on-device voice."
        DubIssue.CUE_TOO_LONG -> if (ar) "الكلام أطول من الوقت المتاح. جرّب صوت تاني؛ مفيش كلام اتقصّ." else "This voice can't fit the text in its cue. Try another voice; speech wasn't cut off."
        DubIssue.AUDIO_FORMAT -> if (ar) "تعذّر قراءة أو تشغيل الصوت اللي المحرّك ولّده." else "Couldn't read or play the audio produced by the engine."
        DubIssue.DISK -> if (ar) "المساحة مش كفاية أو ملف الدبلجة ما اتحفظش." else "Not enough space, or the dub couldn't be saved."
        DubIssue.SOURCE_CHANGED -> if (ar) "الفيديو أو الـSRT اتغيّر. حدّث الشاشة وجرّب تاني." else "The video or subtitle file changed. Refresh and try again."
        DubIssue.SYNTHESIS -> if (ar) "المحرّك ما قدرش يولّد الصوت. جرّب صوت تاني أو حدّث القائمة." else "The engine couldn't synthesize audio. Try another voice or refresh."
        DubIssue.AZURE_SETUP -> if (ar) "راجع مفتاح Azure Speech ومنطقة المورد في الإعدادات." else "Check the Azure Speech key and resource region in Settings."
        DubIssue.AZURE_AUTH -> if (ar) "Azure رفض المفتاح. اتأكد إنه مفتاح مورد Speech وإن المنطقة مطابقة." else "Azure refused the key. Check that it belongs to a Speech resource in the selected region."
        DubIssue.AZURE_LIMIT -> if (ar) "Azure وصل لحد الطلبات أو الحصة. جرّب بعد شوية أو راجع حسابك." else "Azure hit a request limit or quota. Try later or check your account."
        DubIssue.AZURE_SERVICE -> if (ar) "Azure ما قدرش يولّد الصوت. راجع المنطقة أو جرّب صوت تاني بعد شوية." else "Azure couldn't synthesize this voice. Check the region or try again with a different voice."
        DubIssue.AZURE_NETWORK -> if (ar) "ما قدرناش نتصل بـ Azure. راجع النت وجرّب المعاينة تاني." else "Couldn't connect to Azure. Check your internet connection and preview again."
        DubIssue.GEMINI_SETUP -> if (ar) "أضف مفتاح Gemini من Google AI Studio في الإعدادات ← مفاتيح الـAPI." else "Add a Google AI Studio key under Settings → API keys → Gemini."
        DubIssue.GEMINI_KEY_FORMAT -> if (ar) "المحفوظ مش باين إنه مفتاح كامل. انسخ المفتاح نفسه من AI Studio، مش الرابط أو الجزء المخفي."
            else "The saved value isn't in a usable format. Copy the full API key from AI Studio, not a link or masked preview."
        DubIssue.GEMINI_KEY_STORAGE -> if (ar) "ما قدرناش نقرأ المفتاح من التخزين المشفّر. راجع مفاتيح الـAPI."
            else "Couldn't read the key from encrypted storage. Check API keys in Settings."
        DubIssue.GEMINI_KEY_REJECTED -> if (ar) "Google رفضت المفتاح: غير صالح أو انتهت صلاحيته. انسخ المفتاح الكامل من AI Studio."
            else "Google rejected the API key as invalid or expired. Copy the full key from AI Studio."
        DubIssue.GEMINI_CONSENT -> if (ar) "اسمح بإرسال الصوت الأصلي للتحليل والنص للتوليد الأول." else "Allow both original-audio analysis and subtitle-text synthesis first."
        DubIssue.GEMINI_LOCAL -> if (ar) "Gemini محتاج ملف صوت أو فيديو محلي، مش رابط أو قائمة بث. جرّب ملف MP4 محفوظ." else "Gemini needs a local audio or video file, not a stream or playlist. Try a saved MP4."
        DubIssue.GEMINI_SIZE -> if (ar) "Gemini رفض حجم طلب التحليل، مش مدة الفيديو بالكامل. جرّب صوت Android أو Azure."
            else "A Gemini analysis request was too large, not the entire video's duration. Try Android or Azure voices."
        DubIssue.GEMINI_AUDIO -> if (ar) "ما قدرناش نقرأ مسار الصوت الأصلي على الجهاز. جرّب ملف MP4 فيه صوت شغّال." else "Couldn't decode the original audio track on-device. Try an MP4 with playable audio."
        DubIssue.GEMINI_CAST -> if (ar) "Gemini رجّع عدد متحدثين أكبر من اللي يقدر يحلّله في جزء واحد."
            else "Gemini returned more speaker labels than it supports in a single audio part."
        DubIssue.GEMINI_ANALYSIS -> if (ar) "Gemini ما رجّعش تحليل صالح للمشهد. جرّب حوار أوضح واتأكد إن توقيت الـSRT ماشي مع الصوت."
            else "Gemini didn't return a usable scene analysis. Try clearer dialogue and check that the SRT timing matches the audio."
        DubIssue.GEMINI_AUTH -> if (ar) "مشروع المفتاح مرفوض أو Gemini API مش مسموح له. راجع صلاحيات المشروع في AI Studio."
            else "The key's project lacks access. Check its Gemini API permissions in AI Studio."
        DubIssue.GEMINI_PROJECT -> if (ar) "Google طلبت مراجعة إتاحة المشروع أو الفوترة أو الرصيد. كادر مش هيغيّر أي حاجة في حسابك."
            else "Google reported a project, billing or credit requirement. Kadr won't change your account."
        DubIssue.GEMINI_LIMIT -> when ((failure as? GeminiHttpFailure)?.quota?.kind) {
            GeminiQuotaKind.DAILY -> if (ar) "الحصة اليومية خلصت. راجع حصة مشروعك في AI Studio أو جرّب بعد تجديدها."
                else "Daily quota exhausted. Check project limits in AI Studio or try after reset."
            GeminiQuotaKind.ZERO -> if (ar) "المشروع ملوش حصة متاحة للموديل ده. راجع الإتاحة في AI Studio."
                else "This project has no quota for this model. Check availability in AI Studio."
            GeminiQuotaKind.SHORT -> if (ar) "Google وقفت الطلب بسبب معدل الطلبات أو التوكنز. جرّب بعد شوية."
                else "Google hit a short-term request or token rate limit. Try again later."
            GeminiQuotaKind.PROJECT -> if (ar) "Google أوقفت الطلب بسبب حد المشروع أو الفوترة. راجع AI Studio."
                else "Google stopped the request at a project or billing limit. Check AI Studio."
            else -> if (ar) "Google وقفت الطلب بسبب حدّ الاستخدام. راجع حدود مشروعك في AI Studio أو اختار صوت Android على الجهاز."
                else "Google stopped the request because of a usage limit. Check AI Studio or choose an offline Android voice."
        }
        DubIssue.GEMINI_MODEL -> if (ar) "موديل الدبلجة مش متاح لمشروع المفتاح. راجع الإتاحة في Google AI Studio." else "A dubbing model is unavailable to this API project. Check availability in Google AI Studio."
        DubIssue.GEMINI_SERVICE -> if (ar) "Gemini ما قدرش يكمل الطلب. جرّب تاني بعد شوية أو اختبر المفتاح في الإعدادات." else "Gemini couldn't complete the request. Try again later or test the key in Settings."
        DubIssue.GEMINI_NETWORK -> if (ar) "الاتصال بـ Gemini اتقطع أو الطلب أخد وقت طويل. راجع النت وجرّب تاني." else "The Gemini connection failed or timed out. Check your internet and try again."
        DubIssue.OFFLINE_SETUP -> if (ar) "الدبلجة المحلية محتاجة أصوات الموبايل ونموذج المتحدثين (للفيديو اللي لسه ما اتحلّلش). نزّلهم من الإعدادات ← أصوات الدبلجة بدون إنترنت، أو من أعلى شاشة تحكم الدبلجة، وجرّب تاني."
            else "Local dubbing needs the phone voices and the speaker model (for a video not analysed yet). Download them in Settings → Offline dubbing voices, or at the top of the dubbing control screen, then try again."
        DubIssue.OFFLINE_CRASH -> if (ar) "محرك أصوات الموبايل وقع (خلل في مكتبة النموذج على الجهاز). التطبيق فضل شغال. جرّب «كمّل بأصوات الموبايل» تاني: هيجرّب إعداد أأمن، وسبب الوقوع هيتسجّل في السجل."
            else "The phone-voice engine crashed (a fault in the model runtime on this device). The app stayed open. Try the phone-voices button again: it will use a safer setting, and the reason is written to the log."
        DubIssue.GROQ_SETUP -> if (ar) "ضيف مفتاح Groq في إعدادات مفاتيح الـAPI عشان يكمّل لما حصة Gemini تخلص." else "Add a Groq key in API keys so dubbing can continue when Gemini's quota runs out."
        DubIssue.GROQ_AUTH -> if (ar) "Groq رفض المفتاح. راجع مفتاح Groq في الإعدادات." else "Groq rejected the key. Check your Groq key in Settings."
        DubIssue.GROQ_TERMS -> if (ar) "لازم تقبل شروط موديل Orpheus مرة واحدة من console.groq.com/playground (صفحة الموديل) وبعدين جرّب تاني." else "Accept the Orpheus model terms once at console.groq.com/playground, then try again."
        DubIssue.GROQ_LIMIT -> if (ar) "Groq كمان وصل لحد الاستخدام. السطور اللي اتولّدت اتحفظت؛ جرّب تاني بعد شوية وهنكمّل من مكانك." else "Groq also hit its usage limit. Finished lines are saved; try again later and it resumes."
        DubIssue.GROQ_SERVICE -> if (ar) "Groq ما قدرش يكمل الطلب. جرّب تاني بعد شوية." else "Groq couldn't complete the request. Try again shortly."
        DubIssue.GROQ_NETWORK -> if (ar) "الاتصال بـ Groq اتقطع. راجع النت وجرّب تاني." else "The Groq connection failed. Check your internet and try again."
        DubIssue.GEMINI_BLOCKED -> if (ar) "Gemini ما رجّعش نتيجة بسبب فلترة المحتوى. الدبلجة القديمة ما اتغيّرتش." else "Gemini blocked the request. The previous dub hasn't changed."
        null -> if (this is IOException) {
            if (ar) "حصل خطأ في قراءة أو حفظ الملف. راجع المساحة المتاحة." else "Couldn't read or save a file. Check available storage."
        } else if (ar) "حصل خطأ في الدبلجة. حدّث القائمة وجرّب تاني." else "Dubbing failed. Refresh and try again."
    }
    val model = (failure as? GeminiHttpFailure)?.let { "\u2066${it.model.id}\u2069 (${it.status})" }
    val detail = if (model == null) text else "$model · $text"
    return failure?.line?.let { (if (ar) "السطر $it: " else "Cue $it: ") + detail } ?: detail
}

/** Pause before the automatic second pass over unspoken lines: just over the per-minute rate-limit window. */
private const val AUTO_REPAIR_WAIT_MS = 65_000L
/** Most lines the dubbing director redoes per run, so a review never burns the free daily quota. */
private const val DIRECTOR_REDO_BUDGET = 4
/** Tone checks per run: each is one small analysis request, so only the hardest-delivery lines are listened to. */
private const val DIRECTOR_TONE_BUDGET = 6

/** Longest the online wording steps (spoken script, shortening) may take before the saved wording is used. */
private const val WORDING_STEP_TIMEOUT_MS = 4 * 60_000L
