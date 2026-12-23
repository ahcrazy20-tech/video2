@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ahcrazy.video2.car

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Speed
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.datasource.DefaultDataSource
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SrtCodec
import java.io.File

/**
 * Experimental: the library's videos on the car screen through the Android Auto "template" app path (sideloaded apps only,
 * needs "Unknown sources" in Android Auto's developer settings). Video shows only while the car reports it is parked;
 * moving or unknown speed = sound only (dub keeps playing). Not tested on a real car.
 */
class VideoCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = CarVideoListScreen(carContext)
    }
}

class CarVideoListScreen(ctx: CarContext) : Screen(ctx) {
    private fun videos(): List<SavedVideo> =
        ((carContext.applicationContext as? Video2Application)?.library?.videos?.value.orEmpty())
            .filter { it.kind != MediaKind.HLS && File(it.localPath).isFile }
            .sortedWith(compareByDescending<SavedVideo> { it.hasDubbedAudio }.thenByDescending { it.createdAt })

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        val limit = 6
        videos().take(limit).forEach { v ->
            list.addItem(Row.Builder().setTitle(v.title)
                .addText(if (v.hasDubbedAudio) "مدبلج" else "الصوت الأصلي")
                .setOnClickListener { carContext.getCarService(ScreenManager::class.java).push(CarVideoPlayScreen(carContext, v)) }
                .build())
        }
        return ListTemplate.Builder().setTitle("Video2").setHeaderAction(Action.APP_ICON)
            .setSingleList(list.setNoItemsMessage("مفيش فيديوهات في المكتبة").build()).build()
    }
}

class CarVideoPlayScreen(ctx: CarContext, private val video: SavedVideo) : Screen(ctx), DefaultLifecycleObserver {
    private val handler = Handler(Looper.getMainLooper())
    private val player: ExoPlayer = ExoPlayer.Builder(ctx).setHandleAudioBecomingNoisy(true).build()
    private val cues: List<SubCue> = runCatching {
        video.subtitleFiles.values.map(::File).firstOrNull { it.isFile }?.let { SrtCodec.parse(it) }.orEmpty()
    }.getOrDefault(emptyList())
    private var parked = false
    private var caption = ""
    private var released = false

    private val ticker = object : Runnable {
        override fun run() {
            if (released) return
            val t = player.currentPosition / 1000.0
            val text = if (parked) cues.firstOrNull { t >= it.startSec && t <= it.endSec }?.original.orEmpty().replace('\n', ' ') else ""
            if (text != caption) { caption = text; invalidate() }
            handler.postDelayed(this, 500)
        }
    }

    init {
        lifecycle.addObserver(this)
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        val factory = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(ctx))
        val videoSrc: MediaSource = factory.createMediaSource(MediaItem.fromUri(Uri.fromFile(File(video.localPath))))
        val source: MediaSource = if (video.hasDubbedAudio) {
            // Picture from the video file, voice from the dubbed track (the original sound is dropped).
            MergingMediaSource(FilteringMediaSource(videoSrc, C.TRACK_TYPE_VIDEO),
                factory.createMediaSource(MediaItem.fromUri(Uri.fromFile(File(video.dubbedAudioPath!!)))))
        } else videoSrc
        player.setMediaSource(source)
        player.prepare()
        if (video.lastPositionSec > 3) player.seekTo((video.lastPositionSec * 1000).toLong())
        applyVideoAllowed()
        player.playWhenReady = true
        runCatching {
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(object : SurfaceCallback {
                override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) { surfaceContainer.surface?.let { player.setVideoSurface(it) } }
                override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) { player.clearVideoSurface() }
            })
        }
        watchSpeed()
        handler.post(ticker)
    }

    private fun applyVideoAllowed() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !parked).build()
    }

    /** Parked = the car reports a speed and it is ~0. Missing permission, old host or no value = not parked (sound only). */
    private fun watchSpeed() {
        if (carContext.carAppApiLevel < 3) return
        runCatching {
            val info = (carContext.getCarService(CarContext.HARDWARE_SERVICE) as CarHardwareManager).carInfo
            info.addSpeedListener(ContextCompat.getMainExecutor(carContext), OnCarDataAvailableListener<Speed> { speed ->
                val raw = speed.rawSpeedMetersPerSecond
                val nowParked = raw.status == CarValue.STATUS_SUCCESS && (raw.value ?: 99f) < 0.5f
                if (nowParked != parked) { parked = nowParked; applyVideoAllowed(); invalidate() }
            })
        }
    }

    override fun onGetTemplate(): Template {
        fun act(title: String, f: () -> Unit) = Action.Builder().setTitle(title).setOnClickListener { f(); invalidate() }.build()
        val strip = ActionStrip.Builder()
            .addAction(act(if (player.isPlaying) "إيقاف" else "تشغيل") { if (player.isPlaying) player.pause() else player.play() })
            .addAction(act("-15") { player.seekTo((player.currentPosition - 15_000).coerceAtLeast(0)) })
            .addAction(act("+15") { player.seekTo(player.currentPosition + 15_000) })
            .build()
        val b = NavigationTemplate.Builder().setActionStrip(strip)
            .setBackgroundColor(CarColor.createCustom(Color.BLACK, Color.BLACK))
        val msg = when {
            !parked -> "الصوت بس دلوقتي. الفيديو بيظهر لما العربية تقف"
            caption.isNotBlank() -> caption
            else -> null
        }
        if (msg != null) b.setNavigationInfo(MessageInfo.Builder(msg).build())
        return b.build()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        released = true
        handler.removeCallbacks(ticker)
        runCatching {
            val app = carContext.applicationContext as? Video2Application
            app?.library?.updatePosition(video, player.currentPosition / 1000.0, player.duration.takeIf { it > 0 }?.div(1000.0))
        }
        player.release()
    }
}
