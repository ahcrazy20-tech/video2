package com.ahcrazy.video2.ui.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.ahcrazy.video2.MainActivity

/**
 * Keeps the process alive while a video's sound plays in the background. The player itself stays in
 * the player screen; this shows a media notification (also on the lock screen) through a
 * [MediaSession] and forwards its buttons to the player.
 */
class PlaybackService : Service() {
    /** Implemented by the player screen that asked for background sound. */
    internal interface Controls {
        val title: String
        val arabic: Boolean
        val playing: Boolean
        val positionMs: Long
        /** Unknown or live streams report 0 or less. */
        val durationMs: Long
        val speed: Float
        fun toggle()
        fun seekTo(positionMs: Long)
        fun stop()
    }

    private var session: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = runCatching {
            MediaSession(this, "Video2Playback").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() { controls?.let { if (!it.playing) it.toggle() } }
                    override fun onPause() { controls?.let { if (it.playing) it.toggle() } }
                    override fun onSeekTo(pos: Long) { controls?.seekTo(pos) }
                    override fun onFastForward() { skip(SKIP_MS) }
                    override fun onRewind() { skip(-SKIP_MS) }
                    override fun onSkipToNext() { skip(SKIP_MS) }
                    override fun onSkipToPrevious() { skip(-SKIP_MS) }
                    override fun onStop() { controls?.stop(); finish() }
                })
                isActive = true
            }
        }.getOrNull()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> {
                try {
                    syncSession()
                    val notification = build()
                    if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                    else startForeground(ID, notification)
                    running = true
                    if (controls == null) finish()
                } catch (_: RuntimeException) { finish() } // The player then pauses in the background as before.
            }
            TOGGLE -> controls?.toggle() ?: finish()
            REWIND -> skip(-SKIP_MS)
            FORWARD -> skip(SKIP_MS)
            STOP -> { controls?.stop(); finish() }
            END -> finish()
            else -> finish()
        }
        return START_NOT_STICKY
    }

    private fun skip(deltaMs: Long) {
        val c = controls ?: return
        val target = (c.positionMs + deltaMs).coerceAtLeast(0L)
        c.seekTo(if (c.durationMs > 0) target.coerceAtMost(c.durationMs) else target)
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
        if (instance === this) instance = null
        session?.run { isActive = false; release() }
        session = null
        super.onDestroy()
    }

    /** Pushes the current title, position and play state to the system (lock screen, headset buttons). */
    private fun syncSession() {
        val s = session ?: return
        val c = controls
        s.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, c?.title ?: "Video2")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, c?.durationMs?.takeIf { it > 0 } ?: -1L)
            .build())
        val playing = c?.playing == true
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or
                PlaybackState.ACTION_STOP)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                (c?.positionMs ?: 0L).coerceAtLeast(0L), if (playing) c?.speed ?: 1f else 0f)
            .build())
    }

    private fun build(): Notification {
        val owner = controls
        val ar = owner?.arabic != false
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, if (ar) "التشغيل في الخلفية" else "Background playback", NotificationManager.IMPORTANCE_LOW)
                .apply { lockscreenVisibility = Notification.VISIBILITY_PUBLIC })
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 44,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        fun action(icon: Int, label: String, name: String, code: Int) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), label, PendingIntent.getService(this, code, command(this, name), flags)).build()
        val playing = owner?.playing == true
        val style = Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2)
        session?.let { style.setMediaSession(it.sessionToken) }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(owner?.title ?: "Video2")
            .setContentText(if (ar) "التشغيل في الخلفية" else "Playing in the background")
            .setOnlyAlertOnce(true).setOngoing(playing).setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setStyle(style)
            .addAction(action(android.R.drawable.ic_media_rew, if (ar) "رجوع ١٠ ثواني" else "Back 10 s", REWIND, 47))
            .addAction(action(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) { if (ar) "إيقاف مؤقت" else "Pause" } else { if (ar) "تشغيل" else "Play" }, TOGGLE, 45))
            .addAction(action(android.R.drawable.ic_media_ff, if (ar) "تقديم ١٠ ثواني" else "Forward 10 s", FORWARD, 48))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, if (ar) "إنهاء" else "Stop", STOP, 46))
            .build()
    }

    internal companion object {
        private const val CHANNEL = "background_audio"
        private const val ID = 44
        private const val SKIP_MS = 10_000L
        private const val START = "com.ahcrazy.video2.audio.START"
        private const val TOGGLE = "com.ahcrazy.video2.audio.TOGGLE"
        private const val REWIND = "com.ahcrazy.video2.audio.REWIND"
        private const val FORWARD = "com.ahcrazy.video2.audio.FORWARD"
        private const val STOP = "com.ahcrazy.video2.audio.STOP"
        private const val END = "com.ahcrazy.video2.audio.END"

        private var controls: Controls? = null
        private var instance: PlaybackService? = null
        /** True only while the foreground notification is really up. */
        var running = false
            private set

        private fun command(context: Context, action: String) = Intent(context, PlaybackService::class.java).setAction(action)

        fun start(context: Context, owner: Controls) {
            controls = owner
            runCatching { ContextCompat.startForegroundService(context, command(context, START)) }
        }

        /** Call when play state, position or speed changed so the notification and lock screen follow. */
        fun refresh(context: Context) {
            val service = instance ?: return
            if (!running) return
            service.syncSession()
            context.getSystemService(NotificationManager::class.java).notify(ID, service.build())
        }

        /** Sent as a command so it is handled after any start that is still on its way. */
        fun end(context: Context, owner: Controls) {
            if (controls !== owner) return
            controls = null
            runCatching { context.startService(command(context, END)) }.onFailure {
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        }
    }
}
