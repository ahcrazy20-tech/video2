package com.ahcrazy.video2.ui.player

import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.CarCallers
import com.ahcrazy.video2.data.DiagLog
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File

/**
 * The library as a listening list for the car (Android Auto) and other media browsers: dubbed videos first, played as sound.
 * A dubbed video plays its dubbed audio track; any other video plays its own sound. Nothing here touches the player screen.
 */
class CarMediaService : MediaLibraryService() {
    private var player: ExoPlayer? = null
    private var session: MediaLibrarySession? = null

    private fun videos(): List<SavedVideo> =
        ((application as? Video2Application)?.library?.videos?.value.orEmpty())
            .filter { it.kind != MediaKind.HLS && File(it.localPath).isFile }
            .sortedWith(compareByDescending<SavedVideo> { it.hasDubbedAudio }.thenByDescending { it.createdAt })

    private fun item(v: SavedVideo): MediaItem {
        val dubbed = v.hasDubbedAudio
        val uri = File(if (dubbed) v.dubbedAudioPath!! else v.localPath)
        return MediaItem.Builder().setMediaId(v.id).setUri(android.net.Uri.fromFile(uri))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(v.title).setArtist(if (dubbed) "مدبلج" else null)
                .setIsPlayable(true).setIsBrowsable(false).build()).build()
    }

    override fun onCreate() {
        super.onCreate()
        val exo = ExoPlayer.Builder(this).setHandleAudioBecomingNoisy(true).build().also { player = it }
        session = MediaLibrarySession.Builder(this, exo, object : MediaLibrarySession.Callback {
            // Only the car, the Assistant, system media controls and this app may browse or play the library (see CarCallers).
            override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                if (callerAllowed(controller)) return MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
                DiagLog.log("car", "refused media browser ${controller.packageName}")
                return MediaSession.ConnectionResult.reject()
            }

            override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?):
                ListenableFuture<LibraryResult<MediaItem>> {
                val root = MediaItem.Builder().setMediaId(ROOT).setMediaMetadata(MediaMetadata.Builder()
                    .setTitle("Video2").setIsPlayable(false).setIsBrowsable(true).build()).build()
                return Futures.immediateFuture(LibraryResult.ofItem(root, params))
            }

            override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
                                       page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                val all = if (parentId == ROOT) videos().map(::item) else emptyList()
                val from = (page * pageSize).coerceAtMost(all.size)
                val chunk = all.subList(from, (from + pageSize).coerceAtMost(all.size))
                return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(chunk), params))
            }

            override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String):
                ListenableFuture<LibraryResult<MediaItem>> {
                val v = videos().firstOrNull { it.id == mediaId }
                return Futures.immediateFuture(if (v == null) LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) else LibraryResult.ofItem(item(v), null))
            }

            override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>):
                ListenableFuture<MutableList<MediaItem>> {
                // A browser asks for an item by id only; the real file comes from the library.
                val all = videos()
                // An id the library does not know is dropped (it used to be played as given, whatever address the caller put in it).
                return Futures.immediateFuture(mediaItems.mapNotNull { m -> all.firstOrNull { it.id == m.mediaId }?.let(::item) }.toMutableList())
            }
        }).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    private fun callerAllowed(controller: MediaSession.ControllerInfo): Boolean {
        if (controller.isTrusted || CarCallers.allowed(controller.packageName, packageName)) return true
        // Other apps the phone ships with (a car maker's media host, the lock screen) are system apps.
        return runCatching { (packageManager.getApplicationInfo(controller.packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0 }.getOrDefault(false)
    }

    override fun onDestroy() {
        session?.release(); session = null
        player?.release(); player = null
        super.onDestroy()
    }

    private companion object { const val ROOT = "root" }
}
