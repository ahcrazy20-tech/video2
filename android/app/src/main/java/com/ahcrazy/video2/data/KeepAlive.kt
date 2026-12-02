package com.ahcrazy.video2.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.ahcrazy.video2.MainActivity
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the process alive (foreground service + partial wake lock) while long cloud work runs: Gemini dubbing and
 * cloud subtitle jobs. Without it Android may freeze or kill the app a few minutes after the screen turns off, which
 * is fatal for dubs that take hours on free-tier rate limits. Work is tracked by key, so several jobs share one service.
 */
object KeepAlive {
    private val labels = ConcurrentHashMap<String, String>()
    internal val active: Map<String, String> get() = labels

    fun acquire(context: Context, key: String, label: String) {
        labels[key] = label
        val app = context.applicationContext
        runCatching { ContextCompat.startForegroundService(app, Intent(app, KeepAliveService::class.java)) }
    }

    fun release(context: Context, key: String) {
        if (labels.remove(key) == null) return
        val app = context.applicationContext
        // The service notices the empty set itself; a poke makes it do so right away.
        runCatching { app.startService(Intent(app, KeepAliveService::class.java)) }
    }

    internal fun summary(): String {
        val values = labels.values.toList()
        return when (values.size) {
            0 -> ""
            1 -> values.first()
            else -> "${values.size} مهام شغالة في الخلفية"
        }
    }
}

class KeepAliveService : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "مهام الخلفية", NotificationManager.IMPORTANCE_LOW))
        // Always promote first: startForegroundService() requires it even when there is nothing left to do.
        try { startForeground(ID, notification()) } catch (_: RuntimeException) { stopSelf(); return START_NOT_STICKY }
        if (KeepAlive.active.isEmpty()) {
            releaseLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        manager.notify(ID, notification())
        if (lock?.isHeld != true) {
            lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Video2:KeepAlive").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 44, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setContentTitle(getString(com.ahcrazy.video2.R.string.app_name))
            .setContentText(KeepAlive.summary().ifBlank { "…" })
            .setSmallIcon(android.R.drawable.stat_sys_download).setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(open).build()
    }

    private fun releaseLock() { lock?.takeIf { it.isHeld }?.release(); lock = null }

    override fun onDestroy() { releaseLock(); super.onDestroy() }

    private companion object {
        const val CHANNEL = "keep_alive"
        const val ID = 44
    }
}
