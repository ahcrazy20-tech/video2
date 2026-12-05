package com.ahcrazy.video2.data.dubbing

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ahcrazy.video2.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A dub that stopped on a spent daily quota keeps every finished line. This sets one quiet alarm for when the quota
 * is back, so a notification tells the user the dub can carry on from where it stopped (opening it resumes it).
 */
object DubReminder {
    private fun intent(ctx: Context, videoId: String, title: String?) =
        Intent(ctx, DubReminderReceiver::class.java).setAction("dub.remind.$videoId")
            .putExtra("videoId", videoId).putExtra("title", title.orEmpty())

    private fun pending(ctx: Context, videoId: String, title: String?) =
        PendingIntent.getBroadcast(ctx, videoId.hashCode(), intent(ctx, videoId, title),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Only worth an alarm when the wait is long (a quota reset), not a per-minute pause. */
    fun schedule(context: Context, videoId: String, title: String?, atMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (atMs - nowMs < 30 * 60_000L) return
        val ctx = context.applicationContext
        runCatching {
            ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC, atMs, pending(ctx, videoId, title))
        }
    }

    fun cancel(context: Context, videoId: String) {
        val ctx = context.applicationContext
        runCatching { ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx, videoId, null)) }
    }
}

/** The video whose waiting dub should carry on by itself as soon as the app opens (set from the reminder notification). */
object DubAutoResume {
    const val ACTION = "com.ahcrazy.video2.RESUME_DUB"
    val pending = MutableStateFlow<String?>(null)
    fun offer(videoId: String?) { if (!videoId.isNullOrBlank()) pending.value = videoId }

    /** Videos still waiting after the one being dubbed ("dub the whole series in order"). Cleared when the sheet is closed. */
    val queue = MutableStateFlow<List<String>>(emptyList())

    /** Starts the first of [ids] now and keeps the rest for after it finishes. */
    fun runAll(ids: List<String>) {
        if (ids.isEmpty()) return
        queue.value = ids.drop(1)
        offer(ids.first())
    }

    /** Called when a dub finished: moves on to the next video of the queue, if any. */
    fun advance() {
        val next = queue.value.firstOrNull() ?: return
        queue.value = queue.value.drop(1)
        offer(next)
    }
}

class DubReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("dub-reminder", "تذكير الدبلجة", NotificationManager.IMPORTANCE_DEFAULT))
        val title = intent.getStringExtra("title").orEmpty()
        val videoId = intent.getStringExtra("videoId").orEmpty()
        val open = PendingIntent.getActivity(context, 45 + videoId.hashCode(),
            Intent(context, MainActivity::class.java).setAction(DubAutoResume.ACTION).putExtra("videoId", videoId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, "dub-reminder")
            .setContentTitle("الدبلجة تقدر تكمل دلوقتي")
            .setContentText(if (title.isBlank()) "الكوتا رجعت. دوس وهتكمل لوحدها من آخر سطر." else "الكوتا رجعت. دوس وهتكمل دبلجة «$title» لوحدها من آخر سطر.")
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true).setContentIntent(open).build()
        runCatching { manager.notify(("dub" + intent.getStringExtra("videoId")).hashCode(), n) }
    }
}
