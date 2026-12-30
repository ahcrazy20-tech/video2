package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.QuotaMode
import com.ahcrazy.video2.core.dubbing.SeriesVoices
import com.ahcrazy.video2.core.dubbing.withSeriesVoices
import com.ahcrazy.video2.core.dubbing.DEFAULT_QUOTA_WAIT_MINUTES
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.JobNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/** The Gemini dubbing options the user last started a dub with, kept so a dub can start later with nobody on the screen. */
internal object HeadlessOptions {
    private const val PREFS = "gemini-last-run"

    fun save(context: Context, o: GeminiOptions) {
        if (!o.consented) return
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("egy", o.egyptianArabic).putBoolean("reactions", o.reactions).putBoolean("fallback", o.allowModelFallback)
            .putInt("lanes", o.parallelLanes).putBoolean("flash", o.speechFlash).putBoolean("lite", o.speechLite)
            .putBoolean("s31", o.speech31).putBoolean("s25", o.speech25).putBoolean("mix", o.mixModels)
            .putString("quota", o.quotaMode.name).putInt("wait", o.quotaWaitMinutes).putBoolean("consented", true).apply()
    }

    fun load(context: Context): GeminiOptions? {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.getBoolean("consented", false)) return null
        return GeminiOptions(true, true, egyptianArabic = p.getBoolean("egy", true), reactions = p.getBoolean("reactions", true),
            allowModelFallback = p.getBoolean("fallback", true), parallelLanes = p.getInt("lanes", 40).coerceIn(1, 40),
            speechFlash = p.getBoolean("flash", true), speechLite = p.getBoolean("lite", true), speech31 = com.ahcrazy.video2.data.ExtraModels.isVerified(GeminiDubModel.SPEAK_31.id),
            speech25 = com.ahcrazy.video2.data.ExtraModels.isVerified(GeminiDubModel.SPEAK_25.id), mixModels = p.getBoolean("mix", false),
            quotaMode = runCatching { QuotaMode.valueOf(p.getString("quota", "SWITCH") ?: "SWITCH") }.getOrDefault(QuotaMode.SWITCH),
            quotaWaitMinutes = p.getInt("wait", DEFAULT_QUOTA_WAIT_MINUTES))
    }
}

/**
 * A complete Gemini dub of one video with no screen: the same steps as the dubbing sheet (analysis, spoken script, voices with
 * backups, director review, render, automatic repair), driven by the options saved from the user's last Gemini dub. Used by the
 * background worker, so a queue of videos can be dubbed at night with the app closed.
 */
internal object HeadlessDub {
    /** Returned by an upgrade run that found no quota or no speaker to move: nothing was changed. */
    const val UPGRADE_NOTHING = -1
    private const val GEMINI_PACE_MS = 4_500L

    /** Dubs [videoId]. Returns the number of lines left unspoken; throws on failure (progress stays saved for a resume). */
    suspend fun run(context: Context, videoId: String, upgrade: Boolean = false): Int {
        return DubBackground.headless(videoId) { runDub(context, videoId, upgrade) }
    }

    /** OneTapDub already owns the slot through DubBackground.start. Never acquire it twice. */
    internal suspend fun runOwned(context: Context, videoId: String): Int = runDub(context, videoId, false)

    private suspend fun runDub(context: Context, videoId: String, upgrade: Boolean): Int {
        val ctx = context.applicationContext
        val app = ctx as Video2Application
        val library = app.library
        val video = library.byId(videoId) ?: throw DubFailure(DubIssue.SOURCE_CHANGED)
        val options = (HeadlessOptions.load(ctx) ?: throw DubFailure(DubIssue.GEMINI_CONSENT)).let { if (upgrade) it.copy(quotaMode = QuotaMode.SWITCH) else it }
        val source = loadDubSource(video)
        val media = withContext(Dispatchers.IO) { GeminiDubMedia.from(video, source, File(ctx.cacheDir, "dub-hls/${video.id}")) }
        val resume = DubResume.forVideo(ctx, video.id)
        val keys = loadGeminiDubKeys(app.settings)
        val health = ctx.getSharedPreferences(GeminiKeyPool.HEALTH_PREFS, Context.MODE_PRIVATE)
        val pool = GeminiKeyPool.forApp(health, keys.slots.zip(keys.configs) { slot, config -> "$slot-${config.fingerprint}" })
        val router = GeminiDubRouter(true, update = { event ->
            (event as? GeminiRoutingEvent.Waiting)?.let { wait ->
                val until = wait.untilMs.takeIf { it > 0 } ?: (System.currentTimeMillis() + wait.seconds * 1000L)
                withContext(Dispatchers.IO) { resume.recordState(DubRunState.WAITING, retryAtMs = until) }
                DubReminder.schedule(ctx, video.id, video.title, until)
            }
        }, pool = pool, basePaceMs = GEMINI_PACE_MS)
        val api = GeminiDubApi(keys.configs.first(), router = router, extraConfigs = keys.configs.drop(1), slots = keys.slots)

        // 1. The wording steps come FIRST, as on the dubbing sheet: the session below is built on the reworded plan, so the voices speak
        // the finished wording (before, the session kept the plain translation and the wording steps only changed the captions).
        // An upgrade never changes wording: it only uses what was saved, so lines already spoken keep matching their saved voices.
        val captions = try { wording(ctx, app, video, source, resume, upgrade) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagLog.log("dub", "wording steps failed, the plain translation is used", e); source }

        // 2. Who speaks each line and how (restored from earlier work when there is any).
        // The on-phone speaker model (when downloaded) writes the speaker notes first, so no audio goes to Gemini for this.
        SpeakerDiarizer.ensureNotes(ctx, captions, media)
        val restored = restoreGeminiDub(resume, captions, media)
        val session = restored ?: analyzeGeminiDub(ctx.cacheDir, captions, media, api, options, resume,
            textFallback = { lines ->
                withContext(Dispatchers.IO) {
                    val cues = lines.map { l -> SubCue(l.number, l.start.toDouble() / DUB_SAMPLE_RATE, l.end.toDouble() / DUB_SAMPLE_RATE, l.text) }
                    StoredAnalysisFile.fromCues(app.translations.analyseText(cues))
                }
            }) { }.let { fresh ->
            val learned = withContext(Dispatchers.IO) { SeriesVoices(File(ctx.filesDir, "series-voices.json")).forTitle(video.title) }
            val next = fresh.direction.withSeriesVoices(learned)
            if (next == fresh.direction) fresh else fresh.withDirection(next)
        }
        session.startRender(options)
        // 3. The speech lanes' quota plan, as on the dubbing sheet.
        val infos = withContext(Dispatchers.IO) { geminiKeyInfos(ctx, keys.slots) }
        val projects = infos.map { it.project }
        val models = listOfNotNull(GeminiDubModel.SPEAK.takeIf { options.speechFlash }, GeminiDubModel.SPEAK_LITE.takeIf { options.speechLite },
            GeminiDubModel.SPEAK_31.takeIf { options.speech31 }, GeminiDubModel.SPEAK_25.takeIf { options.speech25 })
        val ttsSettings = TtsSettings(models = models, maxLanes = options.parallelLanes, mixModels = options.mixModels)
        val capacity = runCatching {
            val lanes = buildTtsLanes(api.keyCount, TtsSettings(models = models, maxLanes = options.parallelLanes)) { projects.getOrNull(it) }
            // An upgrade only counts lanes that are not resting now: a night with no quota left must not start a dub.
            (if (upgrade) lanes.count { pool.isLaneAvailable(it.key, it.model.id) } else lanes.size) *
                com.ahcrazy.video2.core.dubbing.GEMINI_REQUESTS_PER_LANE_PER_DAY
        }.getOrDefault(0)
        if (upgrade) {
            // Progressive dub: speakers on backup voices go back to Gemini while today's quota lasts; nothing to spend, nothing to do.
            val back = session.planUpgrade(options, capacity)
            DiagLog.log("dub", "upgrade: $back speaker(s) back to Gemini, ${session.backupSpeakers().size} still on backup voices, capacity $capacity requests")
            if (back == 0) return UPGRADE_NOTHING
        } else runCatching { session.planQuota(options, capacity) }
        withContext(Dispatchers.IO) { session.recordPlan(options); resume.recordState(DubRunState.RUNNING) }

        // 4. The backup voices, in the same order as on the sheet.
        val groq = loadGroqDubConfig(app.settings)?.let { GroqSpeechFallback(GroqDubEngine(it, waiting = { })) { } }
        val google = loadGoogleTtsConfig(app.settings)?.let { GoogleCloudSpeechFallback(it) { } }
        val azure = loadAzureSpeechFallbackConfig(app.settings)?.let {
            AzureSpeechFallback(AzureDubEngine(it), usage = AzureCharCounter(ctx.getSharedPreferences("azure-usage", Context.MODE_PRIVATE))) { }
        }
        val paid = listOfNotNull(azure?.let { "Azure" to it }, groq?.let { "Groq" to it }, google?.let { "Google" to it })
        val firstFallback: GeminiSpeechFallback? = when (paid.size) { 0 -> null; 1 -> paid.first().second; else -> OrderedSpeechFallback(paid) }
        var offlineEngine: SupertonicVoice? = null
        val offline = if (!SupertonicModel.isReady(ctx)) null else SupertonicSpeechFallback(SupertonicRemote(ctx).also { offlineEngine = it }) { }
        val fallback = ChainedSpeechFallback(firstFallback, EdgeSpeechFallback(EdgeTtsEngine(ctx.cacheDir)) { }, offline = offline,
            offlineFirst = ctx.getSharedPreferences("offline-voices", Context.MODE_PRIVATE).getBoolean("first", false),
            live = loadLiveSpeechFallback(app.settings))
        val quotaWait = if (options.quotaMode != QuotaMode.WAIT) null else GeminiQuotaWait { minutes ->
            val soonest = pool.soonestRetryMs(GeminiTask.SPEECH)
            val limit = minutes * 60_000L
            val ms = if (soonest != null && soonest < limit) soonest + 1_000L else limit
            withContext(Dispatchers.IO) { resume.recordState(DubRunState.WAITING, retryAtMs = System.currentTimeMillis() + ms) }
            DubReminder.schedule(ctx, video.id, video.title, System.currentTimeMillis() + ms)
            delay(ms)
            withContext(Dispatchers.IO) { resume.recordState(DubRunState.RUNNING) }
            ms
        }
        val chosen = DubSelection.Gemini(session, api, options, fallback, null, null, quotaWait)
        try {
            // Wording is done (step 1); check the disk before any voice is made.
            withContext(Dispatchers.IO) { checkDubSpace(library.dubsDir, captions.plan) }
            // 5. Parallel speech, director review, render.
            if (app.settings.dubDirector.first()) try { withContext(Dispatchers.IO) { session.directLines(ctx, app.translations, video.id, options) } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { DiagLog.log("dub", "director notes failed", e) }
            prefetch(ctx, video.id, resume, chosen, pool, ttsSettings, projects)
            try { withContext(Dispatchers.IO) { session.directorReview(api, options, 4, 6) } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { DiagLog.log("dub", "director review failed", e) }
            val cinematic = app.settings.cinematicEffects.first()
            suspend fun render() = saveDub(ctx, library, video, captions, chosen, onUnfittable = { true }, progress = { done, total ->
                withContext(Dispatchers.IO) { resume.recordState(DubRunState.RUNNING) }
                DubBackground.report(video.id, done, total)
            }, cinematic = cinematic)
            val report = DubSteps.renderWithRepair(repair = true) { render() }
            withContext(Dispatchers.IO) { resume.recordState(DubRunState.DONE, skipped = report.skipped + report.unspoken) }
            DubReminder.cancel(ctx, video.id)
            withContext(Dispatchers.IO) { runCatching { SeriesVoices(File(ctx.filesDir, "series-voices.json")).learn(video.title, session.direction) } }
            if (!upgrade) JobNotifier.dubFinished(ctx, video, report.skipped.size + report.unspoken.size)
            return report.skipped.size + report.unspoken.size
        } catch (e: CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { resume.recordState(DubRunState.PAUSED) }
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.IO) { resume.recordState(DubRunState.FAILED, (e as? DubFailure)?.issue?.name) }
            JobNotifier.dubStopped(ctx, video, e.message ?: e.javaClass.simpleName)
            throw e
        } finally {
            offlineEngine?.close()
        }
    }

    /**
     * The wording steps before any session exists (see [DubSteps.wording]); an upgrade only applies saved wording. A run that is
     * stopped here is recorded as paused, as a stop later in the dub is.
     */
    private suspend fun wording(ctx: Context, app: Video2Application, video: com.ahcrazy.video2.core.model.SavedVideo, source: DubSource,
                                resume: DubResume, upgrade: Boolean): DubSource {
        if (!upgrade) withContext(Dispatchers.IO) { resume.recordState(DubRunState.RUNNING) }
        try {
            return DubSteps.wording(ctx, app, video, source, online = !upgrade)
        } catch (e: CancellationException) {
            if (!upgrade) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { resume.recordState(DubRunState.PAUSED) }
            throw e
        }
    }

    private suspend fun prefetch(ctx: Context, videoId: String, resume: DubResume, selection: DubSelection.Gemini, pool: GeminiKeyPool,
                                 settings: TtsSettings, projects: List<String?>) {
        DubSteps.prefetch(selection, pool, settings, projects) { p ->
            DubBackground.report(videoId, p.done, p.total)
            withContext(Dispatchers.IO) { resume.recordState(DubRunState.RUNNING) }
        }
    }
}
