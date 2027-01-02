package com.ahcrazy.video2

import android.app.Application
import com.ahcrazy.video2.core.media.DownloadCooldowns
import com.ahcrazy.video2.data.AppSettings
import com.ahcrazy.video2.data.DownloadManager
import com.ahcrazy.video2.data.ExternalResolver
import com.ahcrazy.video2.data.LibraryStore
import com.ahcrazy.video2.data.MagicSearchRepository
import com.ahcrazy.video2.data.SmartDownloads
import com.ahcrazy.video2.data.SmartServers
import com.ahcrazy.video2.data.TranslationManager
import com.ahcrazy.video2.data.backup.LibraryBackup
import com.ahcrazy.video2.data.offline.OfflineModels
import com.ahcrazy.video2.data.offline.OfflineWork
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Manual DI container (the iOS app injects the same stores as EnvironmentObjects). */

class Video2Application : Application() {
    internal val downloadCooldowns = DownloadCooldowns(SmartServers::cooldownGroup)
    internal val externalResolver by lazy { ExternalResolver(cooldowns = downloadCooldowns) }
    internal val smartDownloads by lazy {
        SmartDownloads(resolve = { endpoint, video, height, title ->
                externalResolver.resolve(SmartServers.typeOf(endpoint), endpoint, video, height, title, null, includeSeparateTracks = true)
            },
            check = { candidate, height -> downloads.probe(candidate.media, candidate.auth, height, automatic = true) },
            cooldowns = downloadCooldowns, resolvePeerTube = externalResolver::peerTube,
            checkExact = { candidate, variant -> downloads.probe(candidate.media, candidate.auth, variant.height,
                automatic = true, exactVariant = variant) })
    }
    internal val offlineWork by lazy { OfflineWork(this) }
    internal val musicSeparator by lazy { com.ahcrazy.video2.data.separation.MusicSeparator(this, library.dubsDir) }
    internal val offlineModels by lazy { OfflineModels(this, offlineWork) }
    internal val speedTest by lazy { com.ahcrazy.video2.data.offline.SpeedTest(this, offlineModels, offlineWork) }
    internal val libraryBackup by lazy { LibraryBackup(this, library, offlineWork) }
    lateinit var settings: AppSettings
    lateinit var library: LibraryStore
    lateinit var downloads: DownloadManager
    lateinit var translations: TranslationManager
    lateinit var magic: MagicSearchRepository
    internal val assistant by lazy { com.ahcrazy.video2.data.VideoAssistant(this, settings) }
    val videoNotes by lazy { com.ahcrazy.video2.data.VideoNotes(this, library, assistant, settings) }

    private fun isVoiceProcess(): Boolean {
        val name = if (android.os.Build.VERSION.SDK_INT >= 28) getProcessName()
        else runCatching { java.io.File("/proc/self/cmdline").readText().trim('\u0000') }.getOrNull()
        return name.orEmpty().endsWith(":tts")
    }

    override fun onCreate() {
        super.onCreate()
        // The offline voice model runs in its own process (":tts"); it needs none of the app's stores.
        if (isVoiceProcess()) return
        com.ahcrazy.video2.data.PerfTrace.mark("application")
        com.ahcrazy.video2.data.DiagLog.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { com.ahcrazy.video2.data.DiagLog.log("crash", "uncaught on ${thread.name}", error) }
            runCatching { com.ahcrazy.video2.data.CrashReports.record(this, thread.name, error) }
            previous?.uncaughtException(thread, error)
        }
        settings = AppSettings(this)
        com.ahcrazy.video2.data.ExtraModels.load(this)
        com.ahcrazy.video2.data.ModelDiscovery.load(this)
        com.ahcrazy.video2.core.net.UsageLedgers.shared = com.ahcrazy.video2.core.net.UsageLedger(
            getSharedPreferences("gemini-usage", MODE_PRIVATE)).also { ledger ->
            // Keys a key test found in the same Google project share one quota, so a spent model is spent for all of them.
            val tests = com.ahcrazy.video2.core.net.KeyTestStore(this)
            ledger.peers = { slot ->
                val project = tests.load(slot)?.project
                if (project == null) listOf(slot) else AppSettings.geminiSlots.filter { tests.load(it)?.project == project }
            }
        }
        com.ahcrazy.video2.core.dubbing.Pronunciation.load(getSharedPreferences("dub-pron", MODE_PRIVATE).getString("text", "").orEmpty())
        library = LibraryStore(this)
        downloads = DownloadManager(this, library, downloadCooldowns)
        translations = TranslationManager(this, library, settings, offlineModels, offlineWork)
        magic = MagicSearchRepository()
        videoNotes.start()
        // Run non-urgent startup checks together off the main thread after first frame settles, instead of spawning 6 raw threads at once.
        val startupScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        startupScope.launch {
            kotlinx.coroutines.delay(2_500L)
            runCatching { com.ahcrazy.video2.data.CrashTrail.report(this@Video2Application) }
            runCatching { settings.purgeRetiredKeys() }
            if (runCatching { settings.dailyUsageReport.first() }.getOrDefault(true)) {
                runCatching { com.ahcrazy.video2.data.UsageReportScheduler.schedule(this@Video2Application) }
            }
            runCatching { com.ahcrazy.video2.data.follow.ShowFollow.schedule(this@Video2Application) }
            runCatching { com.ahcrazy.video2.data.CrashReports.uploadPending(this@Video2Application, settings) }
            runCatching { com.ahcrazy.video2.data.ExtraModels.probeIfDue(this@Video2Application, settings) }
            runCatching { com.ahcrazy.video2.data.ModelDiscovery.refreshIfDue(this@Video2Application, settings) }
            runCatching { com.ahcrazy.video2.data.KeyDoctor.refreshIfDue(this@Video2Application, settings) }
        }
        // Rich "finished" notifications for translations (when the app is in the background).
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default).launch {
            var seen = emptyMap<String, com.ahcrazy.video2.core.model.TranslationJob>()
            translations.jobs.collect { list ->
                val old = seen
                seen = list.associateBy { it.id }
                if (old.isNotEmpty()) list.forEach { job ->
                    val thumb = library.videos.value.firstOrNull { it.id == job.videoId }?.thumbnailPath
                    com.ahcrazy.video2.data.JobNotifier.translationChanged(this@Video2Application, old[job.id], job, thumb)
                }
            }
        }
        com.ahcrazy.video2.data.PerfTrace.mark("application ready")
    }
}
fun android.app.Activity.app(): Video2Application = application as Video2Application
