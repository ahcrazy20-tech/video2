package com.ahcrazy.video2.data.cast

import android.app.Activity
import android.content.Context
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.CastMediaControlIntent
import java.io.File

/** Tells the Cast SDK which receiver to use: the standard media player built into every Chromecast. */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID).build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/**
 * Sends a finished video file (for a dubbed video: the exported MP4 with the dub in it) to a Chromecast. The phone serves the
 * file over the local network; the TV pulls it from there. Every call is guarded: no Google Play services, no Wi-Fi or no
 * Chromecast ends in a short message, never a crash.
 */
internal object CastHelper {
    private var server: LocalFileServer? = null
    private var listener: SessionManagerListener<CastSession>? = null
    private var castContext: CastContext? = null

    fun castFile(activity: Activity, file: File, title: String, startMs: Long, status: (String?) -> Unit, ar: Boolean) {
        val context = runCatching { CastContext.getSharedInstance(activity.applicationContext) }.getOrNull()
        if (context == null) { status(if (ar) "Chromecast مش متاح على الجهاز ده (محتاج خدمات Google Play)" else "Chromecast isn't available on this phone (needs Google Play services)"); return }
        castContext = context
        stop()
        castContext = context
        val local = LocalFileServer(file)
        val url = runCatching { local.start() }.getOrNull()
        if (url == null) { status(if (ar) "الموبايل مش متصل بـWi-Fi. اتصل بنفس شبكة الـChromecast." else "The phone isn't on Wi-Fi. Join the Chromecast's network."); return }
        server = local
        fun load(session: CastSession) {
            val client = session.remoteMediaClient
            if (client == null) { status(if (ar) "ما قدرتش أكلم الـChromecast" else "Couldn't reach the Chromecast"); return }
            val meta = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply { putString(MediaMetadata.KEY_TITLE, title) }
            val info = MediaInfo.Builder(url).setContentType("video/mp4").setStreamType(MediaInfo.STREAM_TYPE_BUFFERED).setMetadata(meta).build()
            client.load(MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true).setCurrentTime(startMs).build())
            status(if (ar) "بيتبث على الـChromecast" else "Casting to the Chromecast")
        }
        val current = context.sessionManager.currentCastSession
        if (current != null && current.isConnected) { load(current); return }
        // No TV picked yet: show the system chooser; the cast starts as soon as a session opens.
        val sessions = object : SessionManagerListener<CastSession> {
            override fun onSessionStarted(session: CastSession, sessionId: String) { load(session) }
            override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) { load(session) }
            override fun onSessionStarting(session: CastSession) {}
            override fun onSessionStartFailed(session: CastSession, error: Int) {
                status(if (ar) "فشل الاتصال بالـChromecast" else "Couldn't connect to the Chromecast"); stop()
            }
            override fun onSessionEnding(session: CastSession) {}
            override fun onSessionEnded(session: CastSession, error: Int) { stop() }
            override fun onSessionResuming(session: CastSession, sessionId: String) {}
            override fun onSessionResumeFailed(session: CastSession, error: Int) {}
            override fun onSessionSuspended(session: CastSession, reason: Int) {}
        }
        listener = sessions
        context.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
        runCatching {
            val dialog = androidx.mediarouter.app.MediaRouteChooserDialog(activity)
            context.mergedSelector?.let { dialog.routeSelector = it }
            dialog.show()
        }.onFailure {
            status(if (ar) "ما قدرتش أفتح قايمة الأجهزة" else "Couldn't open the device list"); stop()
        }
    }

    fun stop() {
        server?.stop(); server = null
        listener?.let { l -> runCatching { castContext?.sessionManager?.removeSessionManagerListener(l, CastSession::class.java) } }
        listener = null
    }
}
