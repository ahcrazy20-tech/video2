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
import com.ahcrazy.video2.data.KeepAlive

internal enum class WatchdogAction { REARM, NOTIFY, NOTHING }

/**
 * What the watchdog does when its alarm fires. [aliveHere] means this very process is still generating the dub.
 * A dub whose last state write is old and was not waiting for a known time was cut off (the app was killed), so the person
 * is told and a tap carries it on from the last saved line.
 */
internal fun watchdogAction(aliveHere: Boolean, state: DubRunState?, retryAtMs: Long, updatedAt: Long, now: Long): WatchdogAction = when {
    aliveHere -> WatchdogAction.REARM
    state == DubRunState.RUNNING && now - updatedAt > DUB_STALE_MS -> WatchdogAction.NOTIFY
    state == DubRunState.WAITING && retryAtMs <= now && now - updatedAt > DUB_STALE_MS -> WatchdogAction.NOTIFY
    else -> WatchdogAction.NOTHING
}

/**
 * Dubbing runs inside the app's own process, so Android can kill it. While a dub runs, a quiet alarm checks every few
 * minutes: if the process died, the alarm (which starts a fresh process) notices and offers to carry on.
 */
object DubWatchdog {
    private const val EVERY_MS = 8L * 60_000L

    private fun pending(ctx: Context, videoId: String, title: String?) =
        PendingIntent.getBroadcast(ctx, 7_000 + videoId.hashCode(),
            Intent(ctx, DubWatchdogReceiver::class.java).setAction("dub.watch.$videoId").putExtra("videoId", videoId).putExtra("title", title.orEmpty()),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun arm(context: Context, videoId: String, title: String?) {
        val ctx = context.applicationContext
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)
                .setAndAllowWhileIdle(AlarmManager.RTC, System.currentTimeMillis() + EVERY_MS, pending(ctx, videoId, title))
        }
    }

    fun disarm(context: Context, videoId: String) {
        val ctx = context.applicationContext
        runCatching { ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx, videoId, null)) }
    }
}

class DubWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val videoId = intent.getStringExtra("videoId").orEmpty().ifBlank { return }
        val title = intent.getStringExtra("title").orEmpty()
        val record = runCatching { DubResume.forVideo(context, videoId).readProgress() }.getOrNull()
        val alive = KeepAlive.active.containsKey("dub:$videoId")
        when (watchdogAction(alive, record?.state, record?.retryAtMs ?: 0L, record?.updatedAt ?: 0L, System.currentTimeMillis())) {
            WatchdogAction.REARM -> DubWatchdog.arm(context, videoId, title)
            WatchdogAction.NOTIFY -> notifyCutOff(context, videoId, title)
            WatchdogAction.NOTHING -> Unit
        }
    }

    private fun notifyCutOff(context: Context, videoId: String, title: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("dub-reminder", "تذكير الدبلجة", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 45 + videoId.hashCode(),
            Intent(context, MainActivity::class.java).setAction(DubAutoResume.ACTION).putExtra("videoId", videoId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, "dub-reminder")
            .setContentTitle("الدبلجة اتقطعت")
            .setContentText(if (title.isBlank()) "التطبيق اتقفل أثناء الدبلجة. دوس وهتكمل لوحدها من آخر سطر." else "التطبيق اتقفل أثناء دبلجة «$title». دوس وهتكمل لوحدها من آخر سطر.")
            .setSmallIcon(android.R.drawable.stat_sys_warning).setAutoCancel(true).setContentIntent(open).build()
        runCatching { manager.notify(("dubcut" + videoId).hashCode(), n) }
    }
}
