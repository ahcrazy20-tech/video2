package com.ahcrazy.video2.data.dubbing

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.dubbing.needsUpgrade
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.KeepAlive
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Progressive dub. When Gemini's daily quota cannot cover a whole episode, the dub still finishes the same day: the speakers
 * the quota could not cover speak with backup voices (Azure, Edge, the phone's own voices). Every night, while charging on
 * Wi-Fi, this worker takes the finished dubs that still have speakers on backup voices and moves whole speakers (most
 * important first) to Gemini as far as the day's quota goes, then renders the dub again. Lines Gemini already made cost nothing.
 */
object DubUpgrade {
    private const val WORK = "dub-upgrade"
    private const val PREFS = "dub-upgrade"
    private const val RETRY_AFTER_MS = 20 * 3_600_000L

    fun enabled(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", true)

    fun setEnabled(context: Context, on: Boolean) {
        val ctx = context.applicationContext
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
        if (on) schedule(ctx) else WorkManager.getInstance(ctx).cancelUniqueWork(WORK)
    }

    internal fun schedule(context: Context) {
        val ctx = context.applicationContext
        val request = PeriodicWorkRequestBuilder<DubUpgradeWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Called when a dub finishes: if some speakers were given to backup voices, make sure the night upgrade is scheduled. */
    fun noteFinished(context: Context, videoId: String) {
        val ctx = context.applicationContext
        if (!enabled(ctx) || HeadlessOptions.load(ctx) == null) return
        runCatching { if (backupSpeakers(ctx, videoId).isNotEmpty()) schedule(ctx) }
    }

    internal fun backupSpeakers(context: Context, videoId: String): Set<Int> =
        DubResume.forVideo(context, videoId).loadSpeakerEngines().first

    internal fun triedRecently(context: Context, id: String): Boolean {
        val at = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("t:$id", 0L)
        return System.currentTimeMillis() - at < RETRY_AFTER_MS
    }

    internal fun markTried(context: Context, id: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("t:$id", System.currentTimeMillis()).apply()
    }

    /** Finished dubs of the library that still have speakers on backup voices. */
    internal fun candidates(app: Video2Application): List<String> = app.library.videos.value.mapNotNull { v ->
        val resume = DubResume.forVideo(app, v.id)
        val done = resume.readProgress()?.state == DubRunState.DONE
        v.id.takeIf { needsUpgrade(resume.loadSpeakerEngines().first, done) && !triedRecently(app, v.id) }
    }
}

class DubUpgradeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (ctx !is Video2Application || !DubUpgrade.enabled(ctx) || HeadlessOptions.load(ctx) == null) return Result.success()
        val ids = DubUpgrade.candidates(ctx)
        if (ids.isEmpty()) return Result.success()
        val key = "dub-upgrade"
        if (!KeepAlive.goForeground(this, "ترقية الدبلجة بصوت Gemini")) KeepAlive.acquire(ctx, key, "ترقية الدبلجة بصوت Gemini")
        try {
            for (id in ids) {
                DubUpgrade.markTried(ctx, id)
                try {
                    // No quota left tonight: the next video would find the same, so stop and try again at the next run.
                    if (HeadlessDub.run(ctx, id, upgrade = true) == HeadlessDub.UPGRADE_NOTHING) break
                } catch (_: DubAlreadyRunning) {
                    // A normal dub owns these files: do not overwrite its takes or progress.
                } catch (e: CancellationException) {
                    DiagLog.log("dub", "dub upgrade of $id stopped by Android (${KeepAlive.stopReasonText(this)})")
                    throw e
                } catch (e: Exception) { DiagLog.log("dub", "dub upgrade of $id failed", e) }
            }
        } finally { KeepAlive.release(ctx, key) }
        return Result.success()
    }
}
