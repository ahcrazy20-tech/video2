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
import com.ahcrazy.video2.core.model.RefinerProvider
import com.ahcrazy.video2.core.model.STTProvider
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.core.model.TranslatorProvider
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.KeepAlive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Autopilot for shows you already dubbed: every few hours, while charging on Wi-Fi, a new episode of such a show in the library
 * is transcribed and translated (if it has no captions yet) and then dubbed with the same options as your last Gemini dub.
 * It does not download episodes by itself: put the episode in the library and leave the rest to the night.
 */
object Autopilot {
    private const val WORK = "autopilot"
    private const val PREFS = "autopilot"

    fun enabled(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", false)

    fun setEnabled(context: Context, on: Boolean) {
        val ctx = context.applicationContext
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
        val wm = WorkManager.getInstance(ctx)
        if (!on) { wm.cancelUniqueWork(WORK); return }
        val request = PeriodicWorkRequestBuilder<AutopilotWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    internal fun triedRecently(context: Context): Set<String> {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        return p.all.filter { (k, v) -> k.startsWith("t:") && v is Long && now - v < 24 * 3_600_000L }.keys.map { it.removePrefix("t:") }.toSet()
    }

    internal fun markTried(context: Context, id: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("t:$id", System.currentTimeMillis()).apply()
    }
}

class AutopilotWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (ctx !is Video2Application || !Autopilot.enabled(ctx) || HeadlessOptions.load(ctx) == null) return Result.success()
        val tasks = com.ahcrazy.video2.core.dubbing.AutopilotPlan.candidates(ctx.library.videos.value, Autopilot.triedRecently(ctx))
        if (tasks.isEmpty()) return Result.success()
        val key = "autopilot"
        if (!KeepAlive.goForeground(this, "الطيار الآلي للمسلسلات")) KeepAlive.acquire(ctx, key, "الطيار الآلي للمسلسلات")
        try {
            for (task in tasks) {
                Autopilot.markTried(ctx, task.video.id)
                try {
                    if (task.needsSubtitles) {
                        val job = ctx.translations.start(task.video.id, SubLang.AUTO, SubLang.of(task.targetLang), STTProvider.AUTO,
                            RefinerProvider.AUTO, TranslatorProvider.AUTO, background = true)
                        var waited = 0L
                        while (waited < 120 * 60_000L) {
                            delay(15_000L); waited += 15_000L
                            val phase = ctx.translations.jobs.value.firstOrNull { it.id == job.id }?.phase
                            if (phase == TranslationPhase.DONE) break
                            if (phase == null || phase == TranslationPhase.FAILED || phase == TranslationPhase.CANCELLED || phase == TranslationPhase.PAUSED) break
                        }
                        if (ctx.translations.jobs.value.firstOrNull { it.id == job.id }?.phase != TranslationPhase.DONE) continue
                    }
                    HeadlessDub.run(ctx, task.video.id)
                } catch (_: DubAlreadyRunning) {
                    // Another owner is already producing this episode.
                } catch (e: CancellationException) {
                    DiagLog.log("dub", "autopilot of ${task.video.id} stopped by Android (${KeepAlive.stopReasonText(this)})")
                    throw e
                } catch (e: Exception) { DiagLog.log("dub", "autopilot of ${task.video.id} failed", e) }
            }
        } finally { KeepAlive.release(ctx, key) }
        return Result.success()
    }
}
