package com.ahcrazy.video2.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import com.ahcrazy.video2.MainActivity
import kotlinx.coroutines.CancellationException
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
        // Android 12+ refuses to start a foreground service while the app is in the background (a night worker, the series
        // autopilot). That used to vanish silently; now the log says it, so a dub that stops after about 10 minutes can be explained.
        runCatching { ContextCompat.startForegroundService(app, Intent(app, KeepAliveService::class.java)) }
            .onFailure { DiagLog.log("keepalive", "foreground service for \"$label\" was refused, the work may be stopped by Android", it) }
    }

    const val CHANNEL = "keep_alive"
    /** The service's own notification; a worker that goes foreground uses [WORKER_NOTIFICATION_ID] so the two never replace each other. */
    const val ID = 44
    const val WORKER_NOTIFICATION_ID = 45

    /**
     * Makes a WorkManager worker (night dub, series autopilot, dub upgrade) a foreground service, so Android does not stop it after
     * about 10 minutes. Returns true when Android allowed it; when it refuses (the app is in the background) the reason is logged and
     * the worker goes on as before, so the caller starts [acquire] instead.
     */
    internal suspend fun goForeground(worker: CoroutineWorker, label: String): Boolean = try {
        worker.setForeground(foregroundInfo(worker.applicationContext, label))
        DiagLog.log("keepalive", "\"$label\" runs as a foreground service")
        true
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        DiagLog.log("keepalive", "Android did not allow a foreground service for \"$label\", the work may be stopped after about 10 minutes", e)
        false
    }

    /** Why Android stopped a worker (API 31+), for the log line written when a night job is cut. */
    internal fun stopReasonText(worker: androidx.work.ListenableWorker): String =
        if (Build.VERSION.SDK_INT >= 31) "stop reason ${worker.stopReason}" else "stop reason unknown"

    private fun foregroundInfo(context: Context, label: String): ForegroundInfo {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "مهام الخلفية", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(context, 44, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL).setContentTitle(context.getString(com.ahcrazy.video2.R.string.app_name))
            .setContentText(label).setSmallIcon(android.R.drawable.stat_sys_download).setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(open).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(WORKER_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(WORKER_NOTIFICATION_ID, notification)
    }

    // Accessed only on the main thread. A stopped service never needs restarting to release a lock.
    internal var refreshService: (() -> Unit)? = null

    fun release(context: Context, key: String) {
        if (labels.remove(key) == null) return
        android.os.Handler(context.mainLooper).post { refreshService?.invoke() }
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
        manager.createNotificationChannel(NotificationChannel(KeepAlive.CHANNEL, "مهام الخلفية", NotificationManager.IMPORTANCE_LOW))
        // Always promote first: startForegroundService() requires it even when there is nothing left to do.
        try { startForeground(KeepAlive.ID, notification()) }
        catch (e: RuntimeException) { DiagLog.log("keepalive", "the keep-alive service could not go foreground", e); stopSelf(); return START_NOT_STICKY }
        KeepAlive.refreshService = { refresh(startId) }
        refresh(startId)
        return START_NOT_STICKY
    }

    private fun refresh(startId: Int) {
        if (KeepAlive.active.isEmpty()) {
            releaseLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return
        }
        getSystemService(NotificationManager::class.java).notify(KeepAlive.ID, notification())
        if (lock?.isHeld != true) {
            lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Video2:KeepAlive").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 44, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, KeepAlive.CHANNEL).setContentTitle(getString(com.ahcrazy.video2.R.string.app_name))
            .setContentText(KeepAlive.summary().ifBlank { "…" })
            .setSmallIcon(android.R.drawable.stat_sys_download).setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(open).build()
    }

    private fun releaseLock() { lock?.takeIf { it.isHeld }?.release(); lock = null }

    override fun onDestroy() { KeepAlive.refreshService = null; releaseLock(); super.onDestroy() }
}
