package com.ahcrazy.video2.ui.player

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon as PipIcon
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Rational
import android.view.LayoutInflater
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.ahcrazy.video2.R
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.DownloadAuth
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.narration.NarrationJobs
import com.ahcrazy.video2.data.narration.NarrationState
import com.ahcrazy.video2.data.narration.NarrationStore
import com.ahcrazy.video2.data.separation.SeparationState
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.core.util.CaptionBackground
import com.ahcrazy.video2.core.util.CaptionColor
import com.ahcrazy.video2.core.util.CaptionPosition
import com.ahcrazy.video2.core.util.CaptionStyle
import com.ahcrazy.video2.core.util.MagicDuration
import com.ahcrazy.video2.core.util.RepeatSegment
import com.ahcrazy.video2.core.util.SubtitleOffset
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.core.util.SubtitleText
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private enum class Panel { TOOLS, SPEED, CAPTIONS, SEARCH, ASSISTANT, SLEEP, MIXER, AUDIO_TRACKS, TEXT_TRACKS }

private data class Playback(
    val playing: Boolean, val active: Boolean, val buffering: Boolean, val ended: Boolean, val seekable: Boolean,
    val live: Boolean, val duration: Long, val error: Int?, val height: Int,
)

private fun Player.playback() = Playback(isPlaying, playWhenReady && playbackState != Player.STATE_ENDED && playerError == null,
    playbackState == Player.STATE_BUFFERING, playbackState == Player.STATE_ENDED, isCurrentMediaItemSeekable,
    isCurrentMediaItemLive, duration.coerceAtLeast(0L), playerError?.errorCode, videoSize.height)

private const val PIP_TOGGLE = "com.ahcrazy.video2.pip.TOGGLE"

/** About as long as the slide of [com.ahcrazy.video2.ui.theme.screenEnter]. */
private const val CONTROLS_AFTER_MS = 320L

/** Phases in which a translation job has partial lines that can already be shown. */
private val liveTranslationPhases = setOf(TranslationPhase.REFINING, TranslationPhase.TRANSLATING, TranslationPhase.SAVING)

private fun oneTapNotice(result: com.ahcrazy.video2.data.dubbing.OneTapResult, ar: Boolean): String = when (result) {
    com.ahcrazy.video2.data.dubbing.OneTapResult.STARTED ->
        if (ar) "بدأت الدبلجة في الخلفية. هييجيلك إشعار لما تخلص." else "Dubbing started in the background. You will get a notification when it is done."
    com.ahcrazy.video2.data.dubbing.OneTapResult.ALREADY_RUNNING -> if (ar) "الدبلجة شغالة بالفعل للفيديو ده." else "This video is already being dubbed."
    com.ahcrazy.video2.data.dubbing.OneTapResult.NEEDS_FIRST_DUB ->
        if (ar) "اعمل دبلجة واحدة من شاشة الدبلجة الأول عشان أحفظ اختياراتك." else "Run one dub from the dubbing screen first so your choices are saved."
    com.ahcrazy.video2.data.dubbing.OneTapResult.NO_VIDEO -> if (ar) "الفيديو مش موجود في المكتبة." else "This video is not in the library."
}

private fun rateLabel(rate: Float) = "${rate.toString().removeSuffix(".0")}×"

@Composable
fun PlayerScreen(
    video: SavedVideo?, streamUrl: String?, streamTitle: String?, ar: Boolean,
    streamKind: MediaKind? = null, streamAuth: DownloadAuth? = null, startAtSec: Double? = null, onBack: () -> Unit,
    onEnded: (() -> Unit)? = null,
) {
    val activity = LocalContext.current as ComponentActivity
    val ctx = activity.applicationContext
    val app = activity.app()
    val scope = rememberCoroutineScope()
    val uri = remember(video?.localPath, streamUrl) { video?.let { Uri.fromFile(File(it.localPath)) } ?: streamUrl?.let(Uri::parse) }
    val kind = video?.kind ?: streamKind
    val title = video?.title ?: streamTitle ?: if (ar) "فيديو" else "Video"
    val player = remember(uri, streamAuth, kind) {
        PlayerClose.now()
        ExoPlayer.Builder(ctx).apply {
            if (video == null && streamAuth != null) {
                val network = OkHttpDataSource.Factory(app.downloads.http.playerClient(streamAuth))
                setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, network)))
            }
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
        }.build().apply {
            if (uri != null) {
                val mime = when (kind) {
                    MediaKind.HLS -> MimeTypes.APPLICATION_M3U8
                    MediaKind.DASH -> MimeTypes.APPLICATION_MPD
                    else -> null
                }
                setMediaItem(MediaItem.Builder().setUri(uri).setMimeType(mime).build())
                if (video != null && startAtSec != null) seekTo((startAtSec * 1_000).toLong())
                else if (video != null && video.lastPositionSec > 5) seekTo((video.lastPositionSec * 1_000).toLong())
                prepare()
                playWhenReady = true
            }
        }
    }
    // True once the viewer asked to leave. The players are then closed after the way back has been drawn; in every other case (the next
    // episode, the activity going away) at once.
    val leaving = remember(player) { AtomicBoolean(false) }
    fun close(old: Player) { if (leaving.get()) PlayerClose.later(old) else old.release() }
    fun goBack() { leaving.set(true); onBack() }
    // The buttons, the timeline and the title are built after the screen has slid in: with everything in one frame, opening a video
    // held the display for 42 to 83 ms on the phone, in the middle of the movement.
    var settled by remember(player) { mutableStateOf(false) }
    LaunchedEffect(player) { delay(CONTROLS_AFTER_MS); settled = true }
    var playback by remember(player) { mutableStateOf(player.playback()) }
    var position by remember(player) { mutableLongStateOf(player.currentPosition) }
    var buffered by remember(player) { mutableLongStateOf(player.bufferedPosition) }
    var rate by remember(player) { mutableFloatStateOf(1f) }
    var muted by remember(player) { mutableStateOf(false) }
    var loop by remember(player) { mutableStateOf(false) }
    var zoomed by remember(player) { mutableStateOf(false) }
    var locked by remember(player) { mutableStateOf(false) }
    var visible by remember(player) { mutableStateOf(true) }
    var activityTick by remember(player) { mutableIntStateOf(0) }
    var scrub by remember(player) { mutableStateOf<Float?>(null) }
    var panel by remember(player) { mutableStateOf<Panel?>(null) }
    var deadline by remember(player) { mutableLongStateOf(0L) }
    // Sound only: the picture is not decoded, which saves battery for dubbed series listened to in the car or in bed.
    var audioOnly by remember(player) { mutableStateOf(false) }
    LaunchedEffect(player, audioOnly) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly).build()
    }
    // The audio and subtitle tracks stored inside the file (a film with several languages lists each one in the tools).
    var fileTracks by remember(player) { mutableStateOf(player.currentTracks) }
    DisposableEffect(player) {
        val listener = object : Player.Listener { override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { fileTracks = tracks } }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    var gestureHud by remember(player) { mutableStateOf<GestureHud?>(null) }
    var heldFrom by remember(player) { mutableStateOf<Float?>(null) }
    var notice by remember(player) { mutableStateOf<String?>(null) }
    var pip by remember(activity) { mutableStateOf(activity.isInPictureInPictureMode) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val canPip = remember(ctx) { ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
    val touchExploration = ctx.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

    // «ترجمة لايف»: while a translation of this video is still running, show the lines it has finished so far.
    val translationJobs by app.translations.jobs.collectAsStateWithLifecycle()
    val liveJobId = video?.let { saved ->
        translationJobs.firstOrNull { it.videoId == saved.id && it.phase in liveTranslationPhases }?.id
    }
    var liveCues by remember(liveJobId) { mutableStateOf(emptyList<SubCue>()) }
    LaunchedEffect(liveJobId) {
        if (liveJobId == null) return@LaunchedEffect
        while (true) {
            liveCues = withContext(Dispatchers.IO) { app.translations.cuesFor(liveJobId) }
            delay(4_000)
        }
    }
    val cues by produceState(emptyList<SubCue>(), video?.subtitleFiles, liveCues) {
        val saved = withContext(Dispatchers.IO) { video?.let { SubtitleText.load(it.subtitleFiles) }.orEmpty() }
        value = saved.ifEmpty { liveCues }
    }
    // Who speaks each line, from the dubbing notes saved beside the captions (empty when the video was never analysed).
    val speakerNotes by produceState(emptyList<Triple<Double, Double, String>>(), video?.subtitleFiles) {
        value = withContext(Dispatchers.IO) {
            val srt = (video?.subtitleFiles?.get("target") ?: video?.subtitleFiles?.get("orig"))?.let(::File)
            if (srt == null) emptyList() else com.ahcrazy.video2.data.dubbing.StoredAnalysisFile.read(
                com.ahcrazy.video2.data.dubbing.StoredAnalysisFile.forSubtitle(srt)).sortedBy { it.start }.map { Triple(it.start, it.end, it.speaker) }
        }
    }
    val speakerIndex = remember(speakerNotes) { com.ahcrazy.video2.core.util.SpeakerColors.indexOf(speakerNotes.map { it.third }) }
    val captionModes = remember(cues) {
        val original = cues.any { it.original.isNotBlank() }
        val translated = cues.any { it.translated.isNotBlank() }
        listOfNotNull(SubMode.OFF, SubMode.ORIGINAL.takeIf { original }, SubMode.TRANSLATED.takeIf { translated }, SubMode.BILINGUAL.takeIf { original && translated })
    }
    var chosenMode by remember(player) { mutableStateOf<SubMode?>(null) }
    val subMode = chosenMode?.takeIf { it in captionModes } ?: captionModes.last()
    // Caption look is shared by all videos; the timing shift belongs to one saved video.
    val captionPrefs = remember(ctx) { ctx.getSharedPreferences("player-captions", Context.MODE_PRIVATE) }
    var subSize by remember(player) { mutableIntStateOf(captionPrefs.getInt("size", 18)) }
    var captionStyle by remember(player) {
        mutableStateOf(CaptionStyle(CaptionColor.of(captionPrefs.getString("color", null)),
            CaptionBackground.of(captionPrefs.getString("background", null)),
            CaptionPosition.of(captionPrefs.getString("position", null))))
    }
    var offsetMs by remember(player) {
        mutableLongStateOf(video?.let { SubtitleOffset.clamp(captionPrefs.getLong("offset:${it.id}", 0L)) } ?: 0L)
    }
    var segment by remember(player) { mutableStateOf(RepeatSegment()) }
    var screenOffAudio by remember(player) { mutableStateOf(false) }
    // The Settings switches decide the starting state; the player tools can still change it for this video.
    val backgroundPref by app.settings.backgroundPlayback.collectAsStateWithLifecycle(null)
    val autoPipPref by app.settings.autoPip.collectAsStateWithLifecycle(true)
    LaunchedEffect(player, backgroundPref) { backgroundPref?.let { screenOffAudio = it } }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(screenOffAudio) {
        // Without this permission (Android 13+) the media notification and lock-screen controls stay hidden.
        if (screenOffAudio && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val dubPath = remember(video?.dubbedAudioPath) { video?.dubbedAudioPath?.takeIf { File(it).isFile } }
    val dub = remember(player, dubPath) {
        dubPath?.let { path -> ExoPlayer.Builder(ctx).build().apply { setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path)))); prepare() } }
    }
    val profilePref by app.settings.outputProfile.collectAsStateWithLifecycle("auto")
    val outputProfile = remember(profilePref, dub) { OutputProfile.of(profilePref) }
    val effectiveProfile = outputProfile.resolved(remember(outputProfile) { OutputProfile.current(ctx) })
    DisposableEffect(dub, effectiveProfile) {
        val fx = dub?.let { attachVoiceGain(it.audioSessionId, effectiveProfile) }
        onDispose { runCatching { fx?.release() } }
    }
    var dubOn by remember(player, dub) { mutableStateOf(dub != null) }
    var dubPlayback by remember(dub) { mutableStateOf(dub?.playback()) }
    val canDub = dub != null

    // Optional instrumental track (music and effects without the voices), prepared on the device by the AI separator.
    val separator = app.musicSeparator
    val separationStates by separator.states.collectAsStateWithLifecycle()
    val separation = video?.let { separationStates[it.id] } ?: SeparationState.Idle
    var musicReady by remember(video?.id) { mutableStateOf(video != null && separator.isReady(video.id)) }
    LaunchedEffect(separation, video?.id) { musicReady = video != null && separator.isReady(video.id) }
    val musicEnabled by app.settings.useSeparatedMusic.collectAsStateWithLifecycle(true)
    val music = remember(player, musicReady, video?.id) {
        if (musicReady && video != null) ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(separator.musicFile(video.id)))); prepare()
        } else null
    }
    var musicPlayback by remember(music) { mutableStateOf(music?.playback()) }
    DisposableEffect(music) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) { musicPlayback = p.playback() }
        }
        music?.addListener(listener)
        onDispose { music?.removeListener(listener); music?.let(::close) }
    }

    // «مسلسل مسموع»: a narrator track for the quiet stretches (built on the phone, see NarrationBuilder), played like the separated music.
    val narrationStates by NarrationJobs.states.collectAsStateWithLifecycle()
    val narrationState = video?.let { narrationStates[it.id] } ?: NarrationState.Idle
    var narrationReady by remember(video?.id) { mutableStateOf(video != null && NarrationStore.isReady(ctx, video.id)) }
    LaunchedEffect(narrationState, video?.id) { narrationReady = video != null && NarrationStore.isReady(ctx, video.id) }
    var narrationOn by remember { mutableStateOf(captionPrefs.getBoolean("narrationOn", true)) }
    val narrator = remember(player, narrationReady, video?.id) {
        if (narrationReady && video != null) ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(NarrationStore.wav(ctx, video.id)))); prepare()
        } else null
    }
    DisposableEffect(narrator) { onDispose { narrator?.let(::close) } }

    DisposableEffect(activity) {
        val previousOrientation = activity.requestedOrientation
        val callback = Consumer<PictureInPictureModeChangedInfo> { info -> pip = info.isInPictureInPictureMode }
        activity.addOnPictureInPictureModeChangedListener(callback)
        onDispose {
            activity.removeOnPictureInPictureModeChangedListener(callback)
            if (activity.requestedOrientation != previousOrientation) activity.requestedOrientation = previousOrientation
        }
    }
    DisposableEffect(activity, landscape, pip) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val previousBehavior = controller.systemBarsBehavior
        if (landscape && !pip) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (landscape && !pip) {
                controller.show(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = previousBehavior
            }
        }
    }
    DisposableEffect(player, activity) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                playback = p.playback()
                position = p.currentPosition
                buffered = p.bufferedPosition
            }
        }
        val lifecycle = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !activity.isInPictureInPictureMode) {
                // Sound continues only when the user asked for it and its notification is really up.
                if (!(screenOffAudio && PlaybackService.running)) player.pause()
                else if (video != null) app.library.savePositionSoon(video, player.currentPosition / 1_000.0,
                    player.duration.takeIf { it > 0 }?.div(1_000.0))
            }
        }
        player.addListener(listener)
        activity.lifecycle.addObserver(lifecycle)
        onDispose {
            activity.lifecycle.removeObserver(lifecycle)
            player.removeListener(listener)
            if (video != null) {
                val last = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
                app.library.savePositionSoon(video, last / 1_000.0, player.duration.takeIf { it > 0 }?.div(1_000.0))
            }
            close(player)
        }
    }
    DisposableEffect(player, dub) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                dubPlayback = p.playback()
                if (p.playerError != null) dubOn = false
            }
        }
        val syncPosition = object : Player.Listener {
            // Screen effects are suspended in the background, so pausing must reach the dub directly.
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (dub == null || !screenOffAudio) return
                if (!isPlaying) dub.pause()
                else if (dubOn && dub.playerError == null) { dub.seekTo(player.currentPosition); dub.play() }
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (dubOn && dub?.playerError == null) dub?.seekTo(newPosition.positionMs)
            }
        }
        if (dub != null) {
            player.addListener(syncPosition)
            dub.addListener(listener)
        }
        onDispose {
            if (dub != null) {
                player.removeListener(syncPosition)
                dub.removeListener(listener)
                close(dub)
            }
        }
    }
    val spokenRanges = remember(video?.dubbedInfo, cues) { duckRanges(video?.dubbedInfo, cues)?.let(::SpeechIndex) }
    LaunchedEffect(player, playback.playing, playback.buffering, spokenRanges, dubOn, rate, visible) {
        if (!playback.playing && !playback.buffering) return@LaunchedEffect
        while (true) {
            position = player.currentPosition
            if (visible || playback.buffering) {
                val nextBuffered = player.bufferedPosition
                if (nextBuffered != buffered) buffered = nextBuffered
            }
            delay(if (dubOn && playback.playing) spokenRanges?.nextTick(position, rate) ?: 250L else 250L)
        }
    }
    val dubLength = dubPlayback?.duration ?: 0L
    val dubActive = dubOn && dub != null && dubPlayback?.error == null && (dubLength == 0L || position < dubLength)
    // A half-built dub only covers the lines finished so far: the original stays audible everywhere else.
    val inSpoken = spokenRanges?.contains(position) ?: true
    val captionTimes = remember(cues) { SpeechIndex(cues.map { (it.startSec * 1000).toLong()..(it.endSec * 1000).toLong() }) }
    val dubReadyToPlay = dubActive && playback.playing && dubPlayback?.playing == true
    val audibleDub = dubReadyToPlay && inSpoken
    val underDub by app.settings.originalUnderDub.collectAsStateWithLifecycle(0)
    val seriesKey = remember(video?.title) { video?.title?.let { com.ahcrazy.video2.core.dubbing.SeriesKey.of(it) } }
    val skipPrefs = remember(ctx) { ctx.getSharedPreferences("series-skip", Context.MODE_PRIVATE) }
    var skipRanges by remember(seriesKey) { mutableStateOf(com.ahcrazy.video2.core.util.SkipRanges.parse(seriesKey?.let { skipPrefs.getString(it, "") })) }
    val flashStore = remember(ctx) { com.ahcrazy.video2.data.FlashcardStore(ctx) }
    var showCards by remember { mutableStateOf(false) }
    var castBusy by remember { mutableStateOf(false) }
    fun castToTv() {
        val v = video ?: return
        if (castBusy) return
        castBusy = true
        val at = player.currentPosition
        scope.launch {
            try {
                // A dubbed video is exported with the dub inside it (the TV cannot play our separate dub track).
                val file = if (v.hasDubbedAudio) {
                    notice = if (ar) "بجهّز الفيديو المدبلج للبث…" else "Preparing the dubbed video…"
                    com.ahcrazy.video2.data.dubbing.DubExport.video(ctx, v, app.musicSeparator.musicFile(v.id).takeIf { app.musicSeparator.isReady(v.id) }) { pct ->
                        notice = if (ar) "بجهّز الفيديو المدبلج للبث… $pct%" else "Preparing the dubbed video… $pct%"
                    }
                } else File(v.localPath).takeIf { it.isFile && it.extension.lowercase() in setOf("mp4", "m4v") }
                if (file == null) {
                    notice = if (ar) "البث بيشتغل مع ملفات MP4 أو فيديو مدبلج" else "Casting works with MP4 files or a dubbed video"
                } else {
                    com.ahcrazy.video2.data.cast.CastHelper.castFile(activity, file, v.title, at, { message -> notice = message }, ar)
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { notice = (if (ar) "ما قدرتش أجهّز البث: " else "Couldn't prepare casting: ") + (e.message ?: e.javaClass.simpleName) }
            finally { castBusy = false }
        }
    }
    var syncBusy by remember { mutableStateOf(false) }
    fun autoSync() {
        val v = video ?: return
        if (syncBusy) return
        syncBusy = true
        notice = if (ar) "بحلل أول ١٠ دقايق من الصوت…" else "Analysing the first 10 minutes of sound…"
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val pcmFile = File(ctx.cacheDir, "sync-${v.id}.pcm")
                    try {
                        com.ahcrazy.video2.data.offline.decodeLocalPcmBounded(File(v.localPath), pcmFile,
                            com.ahcrazy.video2.data.offline.MAX_LOCAL_SECONDS, {}, headSeconds = 600)
                        val bytes = pcmFile.readBytes()
                        val pcm = ShortArray(bytes.size / 2) { i -> ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xff)).toShort() }
                        com.ahcrazy.video2.core.util.SubtitleSync.bestOffset(com.ahcrazy.video2.core.util.SubtitleSync.speechFrames(pcm), cues)
                    } finally { pcmFile.delete() }
                }
            }
            syncBusy = false
            val found = outcome.getOrNull()
            notice = when {
                outcome.isFailure -> if (ar) "ما قدرتش أحلل صوت الفيديو ده" else "Couldn't analyse this video's sound"
                found == null -> if (ar) "ما قدرتش أتأكد من التوقيت (كلام قليل أو موسيقى كتير). ظبّطه يدوي." else "Couldn't tell the timing (little speech or too much music). Adjust it by hand."
                else -> {
                    offsetMs = SubtitleOffset.clamp(found.offsetMs)
                    captionPrefs.edit().putLong("offset:${v.id}", offsetMs).apply()
                    if (ar) "التوقيت اتظبط: ${SubtitleOffset.label(offsetMs, true)}" else "Timing set: ${SubtitleOffset.label(offsetMs, false)}"
                }
            }
        }
    }
    var wordLight by remember { mutableStateOf(captionPrefs.getBoolean("wordLight", false)) }
    var speakerColors by remember { mutableStateOf(captionPrefs.getBoolean("speakerColors", true)) }
    var autoNext by remember { mutableStateOf(captionPrefs.getBoolean("autoNext", false)) }
    LaunchedEffect(player, playback.ended, autoNext) {
        if (playback.ended && autoNext && onEnded != null) {
            notice = if (ar) "الحلقة الجاية بعد ٥ ثواني…" else "Next episode in 5 seconds…"
            delay(5_000)
            onEnded()
        }
    }
    var dubGain by remember { mutableStateOf(captionPrefs.getFloat("dubGain", 1f).coerceIn(0.2f, 1f)) }
    var musicGain by remember { mutableStateOf(captionPrefs.getFloat("musicGain", 1f).coerceIn(0f, 1f)) }
    // With a separated music track under a finished dub, the original (voices included) is only needed where a caption is
    // on screen but no dubbed line covers it (a line the dub skipped). Otherwise smart ducking of the original is used.
    val musicMode = music != null && musicEnabled && musicPlayback?.error == null && dubActive && video?.dubbedInfo?.partial != true
    val undubbed = musicMode && !inSpoken && position in captionTimes
    LaunchedEffect(narrator, muted) { narrator?.volume = if (muted) 0f else 1f }
    LaunchedEffect(player, dub, music, muted, audibleDub, dubReadyToPlay, underDub, musicMode, undubbed, effectiveProfile, dubGain, musicGain) {
        // If the dubbed file hasn't loaded, failed, or ended before the video, don't leave the original muted.
        // While the dub speaks the original can stay faintly audible (music and effects) at the chosen level.
        // Smooth ramp (about 0.25 s) so the music does not jump at every line boundary.
        music?.volume = if (muted || !musicMode) 0f else musicGain
        val target = if (muted) 0f else if (musicMode) (if (undubbed) 1f else 0f) else originalVolume(audibleDub, (underDub * effectiveProfile.underScale).toInt())
        // Never make speech wait for the original track's fade.
        dub?.volume = if (muted || !dubReadyToPlay) 0f else dubGain
        if (muted) {
            player.volume = 0f
            return@LaunchedEffect
        }
        val from = player.volume
        // Suppress original dialogue immediately; fade only on release, so the first dubbed syllables cannot overlap a fade-down.
        if (target > from + 0.01f) for (step in 1..5) {
            player.volume = from + (target - from) * step / 5f
            delay(50)
        }
        player.volume = target
    }
    // For the log: which dub file this player uses and what it does a few seconds into playback (a silent dub shows up here).
    LaunchedEffect(dubPath, dubPlayback?.error, dubPlayback?.duration) {
        if (dubPath != null) com.ahcrazy.video2.data.DiagLog.log("player", "dub track: ${File(dubPath).length() / 1024} KB, length ${dubPlayback?.duration} ms, " +
            "partial=${video?.dubbedInfo?.partial}, spoken ranges ${(video?.dubbedInfo?.spokenMs?.size ?: 0) / 2}, error=${dubPlayback?.error}")
        else if (video?.dubbedAudioPath != null) com.ahcrazy.video2.data.DiagLog.log("player", "dub track missing on disk: ${video?.dubbedAudioPath}")
    }
    // The flags are read again when the log line is written (an effect keeps the values of the moment it started otherwise),
    // and the volumes are read from the players themselves.
    val soundFlags = androidx.compose.runtime.rememberUpdatedState(
        "dubOn=$dubOn active=$dubActive audible=$audibleDub inSpoken=$inSpoken musicMode=$musicMode undubbed=$undubbed muted=$muted dubPlaying=${dubPlayback?.playing} at ${position} ms")
    LaunchedEffect(dub, playback.playing) {
        if (dub == null || !playback.playing) return@LaunchedEffect
        delay(4_000)
        com.ahcrazy.video2.data.DiagLog.log("player", "sound check: ${soundFlags.value} dubVolume=${dub.volume} originalVolume=${player.volume} musicVolume=${music?.volume}")
    }
    // Single coordinated follower loop for secondary audio tracks (music, narrator, dub) instead of 3 separate 100ms wakeups.
    LaunchedEffect(player, music, musicMode, narrator, narrationOn, dub, dubActive, playback.playing, rate) {
        val followMusic = music != null && musicMode && playback.playing
        val followNarrator = narrator != null && narrationOn && playback.playing
        val followDub = dub != null && dubActive && playback.playing
        if (!followMusic) music?.pause()
        if (!followNarrator) narrator?.pause()
        if (!followDub) dub?.pause()
        if (!followMusic && !followNarrator && !followDub) return@LaunchedEffect
        val startPos = player.currentPosition
        if (followMusic) {
            if (music!!.playbackParameters.speed != rate) music.setPlaybackSpeed(rate)
            if (!music.isPlaying) { music.seekTo(startPos); music.play() }
        }
        if (followNarrator) {
            if (narrator!!.playbackParameters.speed != rate) narrator.setPlaybackSpeed(rate)
            if (!narrator.isPlaying) { narrator.seekTo(startPos); narrator.play() }
        }
        if (followDub) {
            if (dub!!.playbackParameters.speed != rate) dub.setPlaybackSpeed(rate)
            if (!dub.isPlaying) { dub.seekTo(startPos); dub.play() }
        }
        var nudgingMusic = false
        var nudgingNarrator = false
        var nudgingDub = false
        var musicLive = followMusic
        var narratorLive = followNarrator
        var dubLive = followDub
        while (musicLive || narratorLive || dubLive) {
            val now = player.currentPosition
            if (musicLive) {
                if (music!!.playerError != null) musicLive = false
                else if (music.playbackState == Player.STATE_READY) nudgingMusic = followVideo(music, now, rate, nudgingMusic)
            }
            if (narratorLive) {
                if (narrator!!.playerError != null) narratorLive = false
                else if (narrator.playbackState == Player.STATE_READY) nudgingNarrator = followVideo(narrator, now, rate, nudgingNarrator)
            }
            if (dubLive) {
                if (dub!!.playerError != null) { dubOn = false; dubLive = false }
                else if (dub.playbackState == Player.STATE_READY) nudgingDub = followVideo(dub, now, rate, nudgingDub)
            }
            delay(100)
        }
    }
    if (screenOffAudio) DisposableEffect(player) {
        val shownTitle = title
        val controls = object : PlaybackService.Controls {
            override val title = shownTitle
            override val arabic = ar
            override val playing: Boolean get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            override val positionMs: Long get() = player.currentPosition
            override val durationMs: Long get() = if (player.isCurrentMediaItemLive) 0L else player.duration.coerceAtLeast(0L)
            override val speed: Float get() = player.playbackParameters.speed
            override fun toggle() {
                if (playing) player.pause()
                else { if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition(); player.play() }
            }
            override fun seekTo(positionMs: Long) { if (player.isCurrentMediaItemSeekable) player.seekTo(positionMs) }
            override fun stop() { player.pause(); screenOffAudio = false }
        }
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_TIMELINE_CHANGED)) PlaybackService.refresh(ctx)
            }
        }
        // Streams also need the network awake while the screen is off.
        player.setWakeMode(if (video != null) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
        player.addListener(listener)
        PlaybackService.start(ctx, controls)
        onDispose {
            player.removeListener(listener)
            // The player may already be released when the whole screen is closing.
            runCatching { player.setWakeMode(C.WAKE_MODE_NONE) }
            PlaybackService.end(ctx, controls)
        }
    }
    LaunchedEffect(player, segment) {
        if (!segment.active) return@LaunchedEffect
        while (true) {
            val ended = player.playbackState == Player.STATE_ENDED
            if (player.playWhenReady) segment.jumpTarget(player.currentPosition, ended)?.let { player.seekTo(it) }
            delay(100)
        }
    }
    LaunchedEffect(player, deadline) {
        if (deadline != 0L) {
            delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            player.pause()
            deadline = 0L
            notice = if (ar) "المؤقت وقف التشغيل" else "Paused by sleep timer"
        }
    }
    LaunchedEffect(visible, playback.playing, playback.buffering, locked, panel, scrub != null, activityTick, pip, touchExploration) {
        if (visible && playback.playing && !playback.buffering && !locked && panel == null && scrub == null && !pip && !touchExploration) {
            delay(4_500)
            visible = false
        }
    }
    LaunchedEffect(playback.error, playback.ended, pip) {
        if (!pip && (playback.error != null || playback.ended)) visible = true
    }
    LaunchedEffect(notice) {
        if (notice != null) { delay(2_400); notice = null }
    }

    fun seek(to: Long) {
        if (!playback.seekable) return
        val target = to.coerceIn(0L, playback.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        player.seekTo(target)
        position = target
        activityTick++
    }
    fun jump(offset: Long) = seek(player.currentPosition + offset)
    fun toggle() {
        if (playback.active) player.pause()
        else { if (playback.ended) player.seekToDefaultPosition(); player.play() }
        activityTick++
    }
    fun rotate() {
        activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        activityTick++
    }
    fun onMute() { muted = !muted; activityTick++ }
    fun pipParams(autoEnter: Boolean): PictureInPictureParams {
        val pixels = player.videoSize
        val aspect = Rational(pixels.width.coerceAtLeast(1), pixels.height.coerceAtLeast(1))
            .takeIf { pixels.height > 0 && it.toDouble() in (1 / 2.39)..2.39 } ?: Rational(16, 9)
        val playing = playback.active
        val toggleIntent = PendingIntent.getBroadcast(ctx, 51, Intent(PIP_TOGGLE).setPackage(ctx.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val label = if (playing) (if (ar) "إيقاف مؤقت" else "Pause") else (if (ar) "تشغيل" else "Play")
        val action = RemoteAction(PipIcon.createWithResource(ctx,
            if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play), label, label, toggleIntent)
        return PictureInPictureParams.Builder().setAspectRatio(aspect).setActions(listOf(action)).apply {
            if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(autoEnter)
        }.build()
    }
    fun enterPip() {
        if (!canPip) return
        if (!runCatching { activity.enterPictureInPictureMode(pipParams(false)) }.getOrDefault(false)) {
            notice = if (ar) "صورة داخل صورة مش متاحة دلوقتي" else "Picture-in-picture is unavailable right now"
        }
    }
    // Leaving the app while a video plays shrinks it into a floating window (Android 12+ does it by itself
    // once armed here; older versions are asked from onUserLeaveHint).
    val pipReady = canPip && autoPipPref && playback.active && playback.error == null && playback.height > 0
    val pipReadyNow by rememberUpdatedState(pipReady)
    LaunchedEffect(pipReady, playback.active, playback.height) {
        runCatching { activity.setPictureInPictureParams(pipParams(pipReady)) }
    }
    DisposableEffect(activity, player) {
        val toggle = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause()
                else { if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition(); player.play() }
            }
        }
        ContextCompat.registerReceiver(activity, toggle, IntentFilter(PIP_TOGGLE), ContextCompat.RECEIVER_NOT_EXPORTED)
        val leaveHint = Runnable { if (Build.VERSION.SDK_INT < 31 && pipReadyNow) enterPip() }
        activity.addOnUserLeaveHintListener(leaveHint)
        onDispose {
            activity.removeOnUserLeaveHintListener(leaveHint)
            runCatching { activity.unregisterReceiver(toggle) }
            // Other screens must not shrink into a window by themselves.
            runCatching {
                activity.setPictureInPictureParams(PictureInPictureParams.Builder().apply {
                    if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(false)
                }.build())
            }
        }
    }
    fun snapshot(time: Long, document: Uri? = null) {
        video ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { savePlayerSnapshot(ctx, video, time, document) }
            notice = if (ok) (if (ar) "اللقطة اتحفظت" else "Snapshot saved") else (if (ar) "ما قدرناش نحفظ اللقطة" else "Couldn’t save the snapshot")
        }
    }
    var snapshotAt by remember(player) { mutableLongStateOf(0L) }
    val createSnapshot = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { result ->
        result?.let { snapshot(snapshotAt, it) }
    }

    // The system's back gesture does what the arrow does; without this it closed the whole app in the middle of a video.
    BackHandler(!pip) { if (locked) { locked = false; visible = true } else goBack() }
    val chrome = !pip && !locked && visible && settled
    // A tap before the controls are in place only brings them sooner.
    val toggleChrome by rememberUpdatedState<() -> Unit>({ if (!locked && !pip) { if (settled) visible = !visible else settled = true; activityTick++ } })
    // The counter restarts the ripple when the same side is tapped again.
    var ripple by remember(player) { mutableStateOf<Pair<Boolean, Int>?>(null) }
    val gestureJump by rememberUpdatedState<(Long) -> Unit>({ offset ->
        if (!locked && !pip && playback.seekable && playback.error == null) {
            jump(offset); visible = true
            ripple = (offset > 0) to ((ripple?.second ?: 0) + 1)
        }
    })
    LaunchedEffect(ripple) { if (ripple != null) { delay(650); ripple = null } }
    LaunchedEffect(gestureHud) { if (gestureHud != null && gestureHud != GestureHud.Fast) { delay(900); gestureHud = null } }
    // Swipes on the picture: brightness (left half), volume (right half) and seeking; holding a finger plays at double speed.
    val audioManager = remember(ctx) { ctx.getSystemService(android.media.AudioManager::class.java) }
    fun readBrightness(): Float {
        val set = activity.window.attributes.screenBrightness
        if (set >= 0f) return set
        return runCatching {
            android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f)
    }
    fun writeBrightness(level: Float) {
        activity.window.attributes = activity.window.attributes.also { it.screenBrightness = level.coerceIn(0.02f, 1f) }
    }
    fun readVolume(): Float {
        val am = audioManager ?: return 0.5f
        return am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat() / am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }
    fun writeVolume(level: Float) {
        val am = audioManager ?: return
        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        runCatching { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(level * max).coerceIn(0, max), 0) }
    }
    DisposableEffect(activity) {
        onDispose {
            // The brightness set by swiping belongs to this screen only.
            runCatching {
                activity.window.attributes = activity.window.attributes.also { it.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }
    fun startHold() {
        if (heldFrom != null || locked || pip || !playback.seekable || !playback.active || playback.error != null) return
        heldFrom = rate
        player.setPlaybackSpeed(2f); rate = 2f
        gestureHud = GestureHud.Fast
    }
    fun endHold() {
        val back = heldFrom ?: return
        heldFrom = null
        player.setPlaybackSpeed(back); rate = back
        if (gestureHud == GestureHud.Fast) gestureHud = null
    }
    val picture = PictureGestures(
        enabled = !pip && !locked, canSeek = playback.seekable && playback.error == null,
        positionMs = { player.currentPosition }, durationMs = { playback.duration },
        brightness = { readBrightness() }, setBrightness = { writeBrightness(it) },
        volume = { readVolume() }, setVolume = { writeVolume(it) },
        commitSeek = { seek(it) }, hud = { gestureHud = it },
    )
    val clock = scrub?.let { (it * playback.duration).toLong() } ?: position
    val at = SubtitleOffset.cueSeconds(position, offsetMs)
    val mode = video?.let { if (ar) "ملف محفوظ" else "Saved file" }
        ?: if (playback.live) (if (ar) "بث مباشر" else "Live stream") else (if (ar) "تشغيل عبر الإنترنت" else "Streaming")
    val format = listOfNotNull(kind?.ext?.uppercase()?.takeIf { kind != MediaKind.OTHER }, playback.height.takeIf { it > 0 }?.let { "${it}p" })
        .joinToString(" · ").ifBlank { null }

    PlayerFrame(chromeVisible = chrome, captionPosition = captionStyle.position, video = {
        AndroidView(factory = { (LayoutInflater.from(it).inflate(R.layout.player_view, null) as PlayerView).apply { isClickable = false } },
            modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.player = null }, update = { view ->
                if (view.player != player) view.player = player
                view.resizeMode = if (zoomed) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                view.keepScreenOn = playback.playing && !pip
            })
        if (!pip && !locked) Box(Modifier.matchParentSize().pictureGestures(picture).pointerInput(playback.seekable, playback.error) {
            val holdFast: suspend androidx.compose.foundation.gestures.PressGestureScope.(androidx.compose.ui.geometry.Offset) -> Unit = {
                val watcher = scope.launch { delay(450); startHold() }
                tryAwaitRelease()
                watcher.cancel()
                endHold()
            }
            if (playback.seekable && playback.error == null) detectTapGestures(onPress = holdFast, onTap = { toggleChrome() }, onDoubleTap = { offset ->
                gestureJump(if (offset.x < size.width / 2f) -10_000L else 10_000L)
            }) else detectTapGestures(onTap = { toggleChrome() })
        }.semantics {
            onClick(label = if (visible) (if (ar) "اخفِ أدوات التشغيل" else "Hide controls") else (if (ar) "اعرض أدوات التشغيل" else "Show controls")) {
                toggleChrome(); true
            }
        })
        if (!pip) ripple?.let { (forward, count) -> key(count) { SeekRipple(forward) } }
    }, header = {
        PlayerHeader(ar, title, format, mode, ::goBack, onTools = { panel = Panel.TOOLS })
    }, center = {
        when {
            pip -> Unit
            locked -> FilledTonalIconButton(onClick = { locked = false; visible = true; activityTick++ }, Modifier.align(Alignment.Center)) {
                Icon(Icons.Filled.Lock, if (ar) "افتح أدوات التشغيل" else "Unlock controls", tint = V2.Mint)
            }
            playback.error != null -> Surface(shape = RoundedCornerShape(17.dp), color = V2.Card) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (ar) "الفيديو ما اشتغلش" else "Couldn’t play this video", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { player.prepare(); player.play() }) { Text(if (ar) "حاول تاني" else "Retry", color = V2.Mint) }
                }
            }
            playback.buffering && !chrome && settled -> CircularProgressIndicator(Modifier.size(36.dp), color = V2.Accent, strokeWidth = 2.dp)
        }
        com.ahcrazy.video2.core.util.SkipRanges.activeAt(skipRanges, position)?.takeIf { !pip && !locked }?.let { part ->
            AssistChip(onClick = { seek(part.last) }, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 110.dp),
                label = { Text(if (ar) "تخطي ⏭" else "Skip ⏭", color = Color.White) },
                colors = AssistChipDefaults.assistChipColors(containerColor = V2.Card))
        }
        val marked = segment
        marked.startMs?.takeIf { chrome }?.let { start ->
            val from = MagicDuration.format(start / 1_000.0)
            val to = marked.endMs?.let { MagicDuration.format(it / 1_000.0) } ?: "…"
            AssistChip(onClick = { segment = RepeatSegment() }, modifier = Modifier.align(Alignment.TopEnd).padding(top = 48.dp),
                label = { Text("A $from – B $to  ✕", color = Color.White, style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)) },
                colors = AssistChipDefaults.assistChipColors(containerColor = V2.Card))
        }
        if (!pip) gestureHud?.let { GestureIndicator(it) }
        if (!pip) notice?.let { message ->
            Surface(Modifier.align(Alignment.TopCenter).padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = V2.Card, shape = RoundedCornerShape(14.dp)) {
                Text(message, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }
    }, captions = {
        if (!pip && subMode != SubMode.OFF && playback.error == null) {
            val tint = if (!speakerColors || speakerIndex.size < 2) null else
                com.ahcrazy.video2.core.util.SpeakerColors.speakerAt(speakerNotes, at)?.let { speakerIndex[it] }
                    ?.let { androidx.compose.ui.graphics.Color(com.ahcrazy.video2.core.util.SpeakerColors.palette[it]) }
            if (wordLight) {
                val o = if (subMode != SubMode.TRANSLATED) com.ahcrazy.video2.core.util.Karaoke.at(cues, at) else null
                val t = if (subMode != SubMode.ORIGINAL) com.ahcrazy.video2.core.util.Karaoke.at(cues, at, translated = true) else null
                PlayerCaptionLines(o?.text, t?.text, subSize, captionStyle, o?.lit ?: -1, t?.lit ?: -1, tint)
            } else PlayerCaptionLines(
                if (subMode != SubMode.TRANSLATED) SrtCodec.cueAt(cues, at, hold = true) else null,
                if (subMode != SubMode.ORIGINAL) SrtCodec.cueAt(cues, at, translated = true, hold = true) else null, subSize, captionStyle, tint = tint)
        }
    }, deck = {
        PlayerDeck(ar, clock, playback.duration,
            if (playback.duration > 0) (buffered.toDouble() / playback.duration).toFloat() else 0f,
            playback.seekable && playback.duration > 0 && playback.error == null, playback.live,
            cues.isNotEmpty(), subMode != SubMode.OFF, landscape, onScrub = { scrub = it }, onScrubEnd = {
                scrub?.let { seek((it * playback.duration).toLong()) }; scrub = null
            }, onCaptions = { panel = Panel.CAPTIONS }, onRotate = ::rotate) {
            PlayerTransport(ar, playback.active, playback.ended, playback.seekable, playback.buffering,
                onBackTen = { jump(-10_000L) }, onToggle = ::toggle, onForwardTen = { jump(10_000L) }, enabled = playback.error == null)
        }
    })

    val audioTracks = remember(fileTracks, ar) { audioTrackOptions(fileTracks, ar) }
    val textTracks = remember(fileTracks, ar) { textTrackOptions(fileTracks, ar) }
    val dismiss: () -> Unit = { panel = null; activityTick++ }
    val localFile = remember(video?.localPath) { video?.let { File(it.localPath).isFile && it.kind != MediaKind.HLS } == true }
    val canSnapshot = localFile && (kind?.isCompleteVideo == true || kind == MediaKind.TS)
    if (!pip) when (panel) {
        Panel.TOOLS -> {
            val off = if (ar) "متوقف" else "Off"
            val on = if (ar) "مفعّل" else "On"
            PlayerTools(ar, listOfNotNull(
                PlayerTool(Icons.Filled.Speed, if (ar) "سرعة التشغيل" else "Playback speed", rateLabel(rate)) { panel = Panel.SPEED },
                PlayerTool(if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp, if (ar) "كتم الصوت" else "Mute", if (muted) on else off) { onMute(); dismiss() },
                PlayerTool(Icons.Filled.Headphones, if (ar) "مسار الصوت (لغة الفيلم)" else "Audio track (language)",
                    audioTracks.firstOrNull { it.selected }?.label) { panel = Panel.AUDIO_TRACKS }.takeIf { audioTracks.size >= 2 },
                PlayerTool(Icons.Filled.ClosedCaption, if (ar) "ترجمة جوه الفيديو" else "Subtitles inside the video",
                    textTracks.firstOrNull { it.selected }?.label ?: off) { panel = Panel.TEXT_TRACKS }.takeIf { textTracks.isNotEmpty() },
                PlayerTool(Icons.Filled.ClosedCaption, if (ar) "الترجمة" else "Captions",
                    if (cues.isNotEmpty()) (if (ar) subMode.ar else subMode.en) else (if (ar) "مفيش ترجمة محفوظة للملف ده" else "No saved captions for this file"),
                    cues.isNotEmpty()) { panel = Panel.CAPTIONS },
                PlayerTool(Icons.Filled.ClosedCaption, if (ar) "تمييز الكلمة أثناء النطق (تقديري)" else "Word highlight while spoken (estimate)", if (wordLight) on else off) {
                    wordLight = !wordLight; captionPrefs.edit().putBoolean("wordLight", wordLight).apply(); dismiss()
                }.takeIf { cues.isNotEmpty() },
                PlayerTool(Icons.Filled.ClosedCaption, if (ar) "لون لكل شخصية في الترجمة" else "A colour for each speaker", if (speakerColors) on else off) {
                    speakerColors = !speakerColors; captionPrefs.edit().putBoolean("speakerColors", speakerColors).apply(); dismiss()
                }.takeIf { speakerIndex.size >= 2 },
                PlayerTool(Icons.Filled.Add, if (ar) "احفظ السطر الحالي ككارت مراجعة" else "Save the current line as a review card") {
                    val front = SrtCodec.cueAt(cues, at)
                    val back = SrtCodec.cueAt(cues, at, translated = true)
                    val before = flashStore.load()
                    val after = if (front != null && back != null) com.ahcrazy.video2.core.util.Flashcards.add(before, front, back, video?.title.orEmpty()) else before
                    if (after.size > before.size) flashStore.save(after)
                    notice = when {
                        front == null || back == null -> if (ar) "مفيش سطر مترجم دلوقتي" else "No translated line right now"
                        after.size > before.size -> if (ar) "الكارت اتحفظ" else "Card saved"
                        else -> if (ar) "الكارت ده محفوظ قبل كده" else "Already saved"
                    }
                    dismiss()
                }.takeIf { cues.isNotEmpty() },
                PlayerTool(Icons.Filled.MusicNote, if (ar) "صوت فقط (يوفّر البطارية)" else "Sound only (saves battery)", if (audioOnly) on else off) { audioOnly = !audioOnly; dismiss() },
                PlayerTool(Icons.Filled.RecordVoiceOver, if (ar) "مسلسل مسموع: راوي للمشاهد الصامتة" else "Audio film: narrator for silent scenes",
                    narrationDetail(narrationState, narrationReady, narrationOn, ar)) {
                    val v = video ?: return@PlayerTool
                    when (narrationState) {
                        is NarrationState.Failed -> { NarrationJobs.clearFailure(v.id); NarrationJobs.start(ctx, v, cues) }
                        is NarrationState.Building -> NarrationJobs.cancel(v.id)
                        NarrationState.Idle -> if (narrationReady) {
                            narrationOn = !narrationOn; captionPrefs.edit().putBoolean("narrationOn", narrationOn).apply(); dismiss()
                        } else { NarrationJobs.start(ctx, v, cues); dismiss() }
                    }
                }.takeIf { video != null && localFile && cues.size >= 5 },
                PlayerTool(Icons.Filled.Speed, if (ar) "الحلقة الجاية تلقائياً (من نفس الفولدر، والشاشة شغالة)" else "Auto-play the next episode (same folder, screen on)", if (autoNext) on else off) {
                    autoNext = !autoNext; captionPrefs.edit().putBoolean("autoNext", autoNext).apply(); dismiss()
                }.takeIf { onEnded != null },
                PlayerTool(Icons.Filled.School, if (ar) "راجع كروت المراجعة" else "Review cards") { showCards = true; dismiss() },
                PlayerTool(Icons.Filled.Search, if (ar) "بحث في الترجمة" else "Search captions", enabled = playback.seekable) { panel = Panel.SEARCH }.takeIf { cues.isNotEmpty() },
                PlayerTool(Icons.Filled.AutoAwesome, if (ar) "المساعد الذكي: ملخص وأسئلة" else "Smart assistant") { panel = Panel.ASSISTANT }
                    .takeIf { video != null && cues.isNotEmpty() },
                PlayerTool(Icons.Filled.RecordVoiceOver, if (ar) "الدبلجة" else "Dubbed audio", if (dubOn) on else off) { dubOn = !dubOn; dismiss() }.takeIf { canDub },
                PlayerTool(Icons.Filled.AutoAwesome, if (ar) "دبلج الفيديو ده تلقائياً" else "Dub this video automatically",
                    if (ar) "تفريغ وترجمة ودبلجة في الخلفية بلمسة واحدة" else "Transcribe, translate and dub in the background with one tap") {
                    video?.let { saved -> dismiss(); notice = oneTapNotice(com.ahcrazy.video2.data.dubbing.OneTapDub.start(ctx, saved.id), ar) }
                }.takeIf { video != null && localFile && !canDub },
                PlayerTool(Icons.Filled.MusicNote, if (ar) "الموسيقى والمؤثرات (فصل بالذكاء الاصطناعي)" else "Music & effects (AI separation)",
                    separationDetail(separation, musicReady, musicEnabled, ar)) {
                    val v = video ?: return@PlayerTool
                    when (separation) {
                        is SeparationState.Failed -> { separator.clearFailure(v.id); separator.start(v) }
                        SeparationState.Idle -> if (musicReady) scope.launch { app.settings.setUseSeparatedMusic(!musicEnabled) } else separator.start(v)
                        else -> separator.cancel(v.id)
                    }
                }.takeIf { canDub && video != null },
                PlayerTool(Icons.Filled.Tune, if (ar) "مازج الصوت (دبلجة / أصل / موسيقى)" else "Sound mixer (dub / original / music)") { panel = Panel.MIXER }.takeIf { canDub },
                PlayerTool(Icons.Filled.VolumeDown, if (ar) "صوت الأصل أثناء الدبلجة" else "Original sound under the dub",
                    if (underDub == 0) (if (ar) "مكتوم" else "Muted") else "$underDub%") {
                    val next = UNDER_DUB_STEPS.firstOrNull { it > underDub } ?: UNDER_DUB_STEPS.first()
                    scope.launch { app.settings.setOriginalUnderDub(next) }
                }.takeIf { canDub },
                PlayerTool(Icons.Filled.VolumeUp, if (ar) "ضبط الصوت للمخرج" else "Sound for this output",
                    (if (ar) outputProfile.titleAr else outputProfile.titleEn) +
                        if (outputProfile == OutputProfile.AUTO) " · " + (if (ar) effectiveProfile.titleAr else effectiveProfile.titleEn) else "") {
                    val next = OutputProfile.entries[(outputProfile.ordinal + 1) % OutputProfile.entries.size]
                    scope.launch { app.settings.setOutputProfile(next.id) }
                }.takeIf { canDub },
                PlayerTool(Icons.Filled.Cast, if (ar) "بث على Chromecast (بالدبلجة)" else "Cast to Chromecast (with the dub)",
                    if (castBusy) (if (ar) "بيجهّز…" else "Preparing…") else null) { dismiss(); castToTv() }.takeIf { video != null },
                PlayerTool(Icons.Filled.Cast, if (ar) "اعرض على التلفزيون" else "Show on TV",
                    if (ar) "يفتح شاشة الإرسال بتاعة الموبايل (Smart View / Cast)" else "Opens your phone's screen cast (Smart View / Cast)") {
                    val opened = castScreenActions().any { runCatching { ctx.startActivity(Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
                    if (!opened) android.widget.Toast.makeText(ctx, if (ar) "الموبايل ده مفيهوش شاشة إرسال. افتح Smart View من لوحة الإعدادات السريعة." else "No cast screen on this phone. Open Smart View from quick settings.", android.widget.Toast.LENGTH_LONG).show()
                    dismiss()
                },
                PlayerTool(Icons.Filled.SkipNext, if (ar) "احفظ مقطع A-B كمقدمة/ملخص للمسلسل" else "Save the A-B part as this show's intro/recap",
                    if (skipRanges.isEmpty()) null else (if (ar) "محفوظ ${skipRanges.size} مقطع" else "${skipRanges.size} saved")) {
                    val seg = segment
                    val a = seg.startMs
                    val b = seg.endMs
                    if (seriesKey != null && seg.active && a != null && b != null) {
                        skipRanges = com.ahcrazy.video2.core.util.SkipRanges.add(skipRanges, a, b)
                        skipPrefs.edit().putString(seriesKey, com.ahcrazy.video2.core.util.SkipRanges.format(skipRanges)).apply()
                        notice = if (ar) "هيظهر زرار «تخطي» في الحلقات التانية" else "A Skip button will show in other episodes"
                    } else notice = if (ar) "حدد مقطع A-B الأول (تكرار مقطع)" else "Set an A-B part first (Repeat a part)"
                    dismiss()
                }.takeIf { seriesKey != null },
                PlayerTool(Icons.Filled.Delete, if (ar) "امسح مقاطع التخطي المحفوظة للمسلسل" else "Clear saved skip parts for this show") {
                    skipRanges = emptyList()
                    seriesKey?.let { skipPrefs.edit().remove(it).apply() }
                    dismiss()
                }.takeIf { seriesKey != null && skipRanges.isNotEmpty() },
                PlayerTool(Icons.Filled.Repeat, if (ar) "تكرار الفيديو" else "Repeat video", if (loop) on else off) {
                    loop = !loop; player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF; dismiss()
                },
                PlayerTool(Icons.Filled.RepeatOne, if (ar) "تكرار مقطع (A‑B)" else "Repeat a part (A‑B)", when {
                    segment.active -> if (ar) "شغال · دوس للإلغاء" else "On · tap to clear"
                    segment.startMs != null -> if (ar) "دوس عند نهاية المقطع (B)" else "Tap at the end of the part (B)"
                    else -> if (ar) "دوس عند بداية المقطع (A)" else "Tap at the start of the part (A)"
                }, playback.seekable) {
                    val before = segment
                    segment = before.mark(player.currentPosition)
                    notice = when {
                        segment.active -> if (ar) "المقطع هيتكرر" else "Repeating this part"
                        before.active -> if (ar) "التكرار اتلغى" else "Repeat cleared"
                        segment == before -> if (ar) "خلّي B بعد A بثانية على الأقل" else "B must be at least a second after A"
                        else -> if (ar) "اتحددت البداية A" else "Start A set"
                    }
                    dismiss()
                }.takeIf { video != null },
                PlayerTool(Icons.Filled.Headphones, if (ar) "الصوت والشاشة مقفولة" else "Sound with screen off", if (screenOffAudio) on else off) {
                    screenOffAudio = !screenOffAudio
                    notice = if (screenOffAudio) (if (ar) "الصوت هيكمل في الخلفية" else "Sound will continue in the background")
                        else (if (ar) "هيقف لما تخرج من التطبيق" else "Will pause when you leave the app")
                    dismiss()
                },
                PlayerTool(Icons.Filled.Timer, if (ar) "مؤقت النوم" else "Sleep timer", if (deadline == 0L) off else {
                    val left = (deadline - SystemClock.elapsedRealtime() + 59_999) / 60_000
                    if (ar) "فاضل $left د" else "$left min left"
                }) { panel = Panel.SLEEP },
                PlayerTool(Icons.Filled.AspectRatio, if (ar) "ملء الشاشة بالقص" else "Zoom to fill", if (zoomed) on else off) { zoomed = !zoomed; dismiss() },
                PlayerTool(Icons.Filled.ScreenRotation, if (landscape) (if (ar) "عرض رأسي" else "Portrait") else (if (ar) "عرض أفقي" else "Landscape")) { dismiss(); rotate() },
                PlayerTool(Icons.Filled.PictureInPictureAlt, if (ar) "صورة داخل صورة" else "Picture-in-picture", enabled = playback.error == null) { dismiss(); enterPip() }.takeIf { canPip },
                PlayerTool(Icons.Filled.Lock, if (ar) "اقفل أدوات التشغيل" else "Lock controls") { dismiss(); locked = true },
                PlayerTool(Icons.Filled.PhotoCamera, if (ar) "احفظ لقطة" else "Save snapshot") {
                    dismiss()
                    snapshotAt = player.currentPosition
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) snapshot(snapshotAt) else createSnapshot.launch(snapshotName())
                }.takeIf { canSnapshot },
                PlayerTool(Icons.Filled.Share, if (ar) "شارك الملف" else "Share file") {
                    dismiss()
                    if (video != null && !sharePlayerFile(activity, video)) notice = if (ar) "المشاركة مش متاحة للملف ده" else "Couldn’t share this file"
                }.takeIf { localFile },
            ), dismiss)
        }
        Panel.SPEED -> PlayerChoices(ar, if (ar) "سرعة التشغيل" else "Playback speed", listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f), rate,
            { if (it == 1f) { if (ar) "عادي · 1×" else "Normal · 1×" } else rateLabel(it) }, dismiss) { newRate ->
            player.setPlaybackSpeed(newRate); rate = newRate; dismiss()
        }
        Panel.AUDIO_TRACKS -> PlayerChoices(ar, if (ar) "مسار الصوت" else "Audio track", audioTracks, audioTracks.firstOrNull { it.selected },
            { it.label }, dismiss) { option -> player.chooseTrack(option); dismiss() }
        Panel.TEXT_TRACKS -> PlayerChoices<TrackOption?>(ar, if (ar) "ترجمة جوه الفيديو" else "Subtitles inside the video", listOf(null) + textTracks,
            textTracks.firstOrNull { it.selected }, { it?.label ?: (if (ar) "إيقاف" else "Off") }, dismiss) { option ->
            if (option == null) player.hideTextTracks() else player.chooseTrack(option)
            dismiss()
        }
        Panel.MIXER -> PlayerMixer(ar, dubGain, { dubGain = it; captionPrefs.edit().putFloat("dubGain", it).apply() },
            underDub, { scope.launch { app.settings.setOriginalUnderDub(it) } },
            musicGain.takeIf { musicMode }, { musicGain = it; captionPrefs.edit().putFloat("musicGain", it).apply() }, dismiss)
        Panel.SLEEP -> PlayerChoices(ar, if (ar) "مؤقت النوم" else "Sleep timer", listOf(0, 15, 30, 45, 60, 90), 0.takeIf { deadline == 0L },
            { if (it == 0) (if (ar) "إلغاء المؤقت" else "Turn timer off") else if (ar) "$it دقيقة" else "$it minutes" }, dismiss) { minutes ->
            deadline = if (minutes == 0) 0L else SystemClock.elapsedRealtime() + minutes * 60_000L
            notice = if (minutes == 0) (if (ar) "المؤقت اتلغى" else "Sleep timer cancelled") else
                (if (ar) "التشغيل هيقف بعد $minutes دقيقة" else "Pausing in $minutes minutes")
            dismiss()
        }
        Panel.CAPTIONS -> PlayerCaptionsSettings(ar, captionModes, subMode, subSize, { chosenMode = it }, {
                subSize = it
                captionPrefs.edit().putInt("size", it).apply()
            }, dismiss, captionStyle, {
                captionStyle = it
                captionPrefs.edit().putString("color", it.color.id).putString("background", it.background.id)
                    .putString("position", it.position.id).apply()
            }, offsetMs, { shift ->
                offsetMs = shift
                video?.let { captionPrefs.edit().putLong("offset:${it.id}", shift).apply() }
            }, onAutoSync = if (localFile && cues.isNotEmpty()) ({ autoSync() }) else null, syncBusy = syncBusy)
        Panel.SEARCH -> PlayerCaptionSearch(ar, cues, dismiss) { cue -> seek(SubtitleOffset.videoMs(cue.startSec, offsetMs)); dismiss() }
        Panel.ASSISTANT -> video?.let { saved ->
            AssistantDialog(saved.id, cues, ar, dismiss) { seconds -> seek(SubtitleOffset.videoMs(seconds, offsetMs)); dismiss() }
        }
        null -> Unit
    }
    if (showCards) FlashcardReview(flashStore, ar) { showCards = false }
}

/** A short flash on the tapped side confirming a ten second jump. */
@Composable
private fun BoxScope.SeekRipple(forward: Boolean) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(600, easing = LinearOutSlowInEasing)) }
    // Physical sides, matching where the finger tapped in both reading directions.
    Box(Modifier.align(if (forward) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft)
        .padding(horizontal = 28.dp).size(96.dp).graphicsLayer {
            val value = progress.value
            scaleX = .65f + .55f * value
            scaleY = .65f + .55f * value
            alpha = 1f - value * value
        }.background(Color.White.copy(alpha = .22f), CircleShape), contentAlignment = Alignment.Center) {
        Text(if (forward) "+10" else "−10", color = Color.White, style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Ltr))
    }
}

private fun narrationDetail(state: NarrationState, ready: Boolean, enabled: Boolean, ar: Boolean): String = when (state) {
    is NarrationState.Building -> (if (ar) "${state.stage} ${state.done} من ${state.total}" else "${state.stage} ${state.done} of ${state.total}") +
        (if (ar) " · دوس للإلغاء" else " · tap to cancel")
    is NarrationState.Failed -> state.message + (if (ar) " · دوس لإعادة المحاولة" else " · tap to retry")
    NarrationState.Idle -> when {
        ready && enabled -> if (ar) "شغّال · دوس للإيقاف" else "On · tap to turn off"
        ready -> if (ar) "متوقف · دوس للتشغيل" else "Off · tap to turn on"
        else -> if (ar) "دوس يجهّز راوي بصوت مجاني يوصف اللقطات الصامتة (طلبات صور لـ Gemini، من غير كوتة الأصوات)" else "Tap to prepare a narrator (free voice) that describes the quiet stretches (Gemini picture requests, no speech quota)"
    }
}

private fun separationDetail(state: SeparationState, ready: Boolean, enabled: Boolean, ar: Boolean): String = when (state) {
    is SeparationState.Downloading -> if (ar) "بينزّل الموديل ${(state.progress * 100).toInt()}٪ · دوس للإلغاء" else "Downloading the model ${(state.progress * 100).toInt()}% · tap to cancel"
    is SeparationState.Decoding -> if (ar) "بيقرا الصوت ${(state.progress * 100).toInt()}٪ · دوس للإلغاء" else "Reading audio ${(state.progress * 100).toInt()}% · tap to cancel"
    is SeparationState.Separating -> {
        val eta = state.etaSeconds?.let { if (ar) " · باقي ~${it / 60 + 1} د" else " · ~${it / 60 + 1} min left" }.orEmpty()
        (if (ar) "بيفصل ${(state.progress * 100).toInt()}٪" else "Separating ${(state.progress * 100).toInt()}%") + eta + (if (ar) " · دوس للإلغاء" else " · tap to cancel")
    }
    is SeparationState.Failed -> (if (ar) state.reason.ar else state.reason.en) + (if (ar) " · دوس لإعادة المحاولة" else " · tap to retry")
    SeparationState.Idle -> when {
        ready && enabled -> if (ar) "شغّال · دوس للإيقاف" else "On · tap to turn off"
        ready -> if (ar) "متوقف · دوس للتشغيل" else "Off · tap to turn on"
        else -> if (ar) "دوس لتجهيزه على الجهاز (موديل ٦٧ ميجا بيتنزّل مرة واحدة)" else "Tap to prepare it on this phone (one-time 67 MB model)"
    }
}

/** Levels the player tool cycles through for the original sound under a dub. */
private val UNDER_DUB_STEPS = listOf(0, 6, 12, 20, 35, 50)

/** The phone's own screen-cast settings, most specific first. Mirroring carries the picture and the dub to the TV. */
internal fun castScreenActions(): List<String> = listOf(
    android.provider.Settings.ACTION_CAST_SETTINGS,
    "android.settings.WIFI_DISPLAY_SETTINGS",
    android.provider.Settings.ACTION_WIRELESS_SETTINGS)

/** Keeps [follower] with the video at [leaderMs]: a small gap is closed by playing 4% faster or slower, a big one by a jump. Returns whether it is nudging. */
private fun followVideo(follower: androidx.media3.exoplayer.ExoPlayer, leaderMs: Long, rate: Float, nudging: Boolean): Boolean =
    when (val move = com.ahcrazy.video2.core.util.FollowSync.decide(follower.currentPosition, leaderMs, nudging)) {
        is com.ahcrazy.video2.core.util.FollowSync.Move.Seek -> { follower.setPlaybackSpeed(rate); follower.seekTo(move.toMs); false }
        is com.ahcrazy.video2.core.util.FollowSync.Move.Rate -> { follower.setPlaybackSpeed(rate * move.factor); true }
        com.ahcrazy.video2.core.util.FollowSync.Move.Keep -> { if (nudging) follower.setPlaybackSpeed(rate); false }
    }
