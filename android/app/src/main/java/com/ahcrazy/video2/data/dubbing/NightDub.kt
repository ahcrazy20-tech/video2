package com.ahcrazy.video2.data.dubbing

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.KeepAlive
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * The night queue: videos to dub while the phone charges on Wi-Fi, with the app closed. Android's WorkManager wakes the app when
 * the conditions hold; the work picks the next video off this list, dubs it (HeadlessDub, with the options of the user's last
 * Gemini dub) and goes on. A dub Android interrupts keeps its saved lines and the work runs again later.
 */
object NightDub {
    private const val PREFS = "night-dub-queue"
    private const val WORK = "night-dub"

    fun queue(context: Context): List<String> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("ids", "").orEmpty()
            .split('\n').filter { it.isNotBlank() }

    private fun save(context: Context, ids: List<String>) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("ids", ids.joinToString("\n")).apply()
    }

    /** True once the user has started a Gemini dub (so the consent to send audio and text to Gemini was given). */
    internal fun ready(context: Context): Boolean = HeadlessOptions.load(context) != null

    fun enqueue(context: Context, ids: List<String>) {
        val ctx = context.applicationContext
        save(ctx, (queue(ctx) + ids).distinct())
        schedule(ctx)
    }

    fun clear(context: Context) {
        save(context, emptyList())
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK)
    }

    internal fun schedule(context: Context) {
        val request = OneTimeWorkRequestBuilder<NightDubWorker>()
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
    }

    internal fun remove(context: Context, id: String) = save(context, queue(context) - id)
}

class NightDubWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (ctx !is Video2Application) return Result.failure()
        val key = "night-dub"
        // As a foreground worker Android does not stop it after about 10 minutes; when Android refuses, the old keep-alive service is tried.
        if (!KeepAlive.goForeground(this, "دبلجة الليل")) KeepAlive.acquire(ctx, key, "دبلجة الليل")
        try {
            while (true) {
                val id = NightDub.queue(ctx).firstOrNull() ?: return Result.success()
                val video = ctx.library.byId(id)
                if (video == null) { NightDub.remove(ctx, id); continue }
                try {
                    HeadlessDub.run(ctx, id)
                    NightDub.remove(ctx, id)
                } catch (_: DubAlreadyRunning) {
                    // Do not drop a queued episode simply because another owner has its files.
                    return Result.retry()
                } catch (e: CancellationException) {
                    DiagLog.log("dub", "night dub of $id stopped by Android (${KeepAlive.stopReasonText(this)}); the queue and saved lines stay")
                    throw e // stopped by Android (unplugged, left Wi-Fi, time limit): the queue and the saved lines stay, the work runs again.
                } catch (e: Exception) {
                    DiagLog.log("dub", "night dub of $id failed", e)
                    // A video that fails is dropped from the queue so one bad file cannot block the others; its saved lines stay.
                    NightDub.remove(ctx, id)
                }
            }
        } finally { KeepAlive.release(ctx, key) }
    }
}
