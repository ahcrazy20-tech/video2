package com.ahcrazy.video2.data

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ahcrazy.video2.MainActivity
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.net.UsageLedgers
import com.ahcrazy.video2.core.net.UsageReport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.Calendar

/** One quiet notification a day (about 8 PM) with how many requests each Gemini key spent and how many keys still have quota. */
object UsageReportScheduler {
    private const val HOUR = 20

    fun nextTrigger(nowMs: Long): Long = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, HOUR); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        if (timeInMillis <= nowMs + 60_000L) add(Calendar.DAY_OF_YEAR, 1)
    }.timeInMillis

    private fun pending(ctx: Context) = PendingIntent.getBroadcast(ctx, 7341,
        Intent(ctx, UsageReportReceiver::class.java).setAction("usage.report"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun schedule(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val ctx = context.applicationContext
        runCatching { ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC, nextTrigger(nowMs), pending(ctx)) }
    }

    fun cancel(context: Context) {
        val ctx = context.applicationContext
        runCatching { ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx)) }
    }
}

class UsageReportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? Video2Application ?: return
        val enabled = runCatching { runBlocking { app.settings.dailyUsageReport.first() } }.getOrDefault(true)
        if (!enabled) return
        UsageReportScheduler.schedule(context)
        val ledger = UsageLedgers.shared ?: return
        val keys = com.ahcrazy.video2.data.AppSettings.geminiSlots.filter { app.settings.getKey(it) != null }
        val report = UsageReport.build(ledger.rows(), ledger.parkedPairs(), keys, System.currentTimeMillis(), true) ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("usage-report", "تقرير الاستهلاك اليومي", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(context, 46, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(context, "usage-report").setContentTitle(report.first).setContentText(report.second.lines().last())
            .setStyle(Notification.BigTextStyle().bigText(report.second)).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true).setContentIntent(open).build()
        runCatching { manager.notify(7341, n) }
    }
}
