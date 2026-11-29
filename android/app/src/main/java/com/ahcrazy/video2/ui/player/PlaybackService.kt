package com.ahcrazy.video2.ui.player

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
import androidx.core.content.ContextCompat
import com.ahcrazy.video2.MainActivity

/**
 * Keeps the process alive while a saved video's sound plays with the screen off. The player
 * itself stays in the player screen; this only shows the notification and forwards its buttons.
 */
class PlaybackService : Service() {
    /** Implemented by the player screen that asked for background sound. */
    internal interface Controls {
        val title: String
        val arabic: Boolean
        val playing: Boolean
        fun toggle()
        fun stop()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> {
                try {
                    val notification = build(this, controls)
                    if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                    else startForeground(ID, notification)
                    running = true
                    if (controls == null) finish()
                } catch (_: RuntimeException) { finish() } // The player then pauses in the background as before.
            }
            TOGGLE -> controls?.toggle() ?: finish()
            STOP -> { controls?.stop(); finish() }
            END -> finish()
            else -> finish()
        }
        return START_NOT_STICKY
    }

    private fun finish() {
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        controls?.stop()
        finish()
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    internal companion object {
        private const val CHANNEL = "background_audio"
        private const val ID = 44
        private const val START = "com.ahcrazy.video2.audio.START"
        private const val TOGGLE = "com.ahcrazy.video2.audio.TOGGLE"
        private const val STOP = "com.ahcrazy.video2.audio.STOP"
        private const val END = "com.ahcrazy.video2.audio.END"

        private var controls: Controls? = null
        /** True only while the foreground notification is really up. */
        var running = false
            private set

        private fun command(context: Context, action: String) = Intent(context, PlaybackService::class.java).setAction(action)

        fun start(context: Context, owner: Controls) {
            controls = owner
            runCatching { ContextCompat.startForegroundService(context, command(context, START)) }
        }

        fun refresh(context: Context) {
            if (running) context.getSystemService(NotificationManager::class.java).notify(ID, build(context, controls))
        }

        /** Sent as a command so it is handled after any start that is still on its way. */
        fun end(context: Context, owner: Controls) {
            if (controls !== owner) return
            controls = null
            runCatching { context.startService(command(context, END)) }.onFailure {
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        }

        private fun build(context: Context, owner: Controls?): Notification {
            val ar = owner?.arabic != false
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Video2 background audio", NotificationManager.IMPORTANCE_LOW))
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val open = PendingIntent.getActivity(context, 44,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
            fun action(label: String, name: String, code: Int) = Notification.Action.Builder(null, label,
                PendingIntent.getService(context, code, command(context, name), flags)).build()
            val playing = owner?.playing == true
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(owner?.title ?: "Video2")
                .setContentText(if (ar) "تشغيل الصوت في الخلفية" else "Playing sound in the background")
                .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open)
                .addAction(action(if (playing) { if (ar) "إيقاف مؤقت" else "Pause" } else { if (ar) "تشغيل" else "Play" }, TOGGLE, 45))
                .addAction(action(if (ar) "إنهاء" else "Stop", STOP, 46))
                .build()
        }
    }
}
