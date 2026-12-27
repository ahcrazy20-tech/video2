package com.ahcrazy.video2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.DetectedMedia
import com.ahcrazy.video2.core.model.DownloadAuth
import com.ahcrazy.video2.core.model.DownloadJob
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.data.PerfTrace
import com.ahcrazy.video2.ui.browser.BrowserScreen
import com.ahcrazy.video2.ui.browser.BrowserSession
import com.ahcrazy.video2.ui.browser.BrowserSessionStore
import com.ahcrazy.video2.ui.browser.BrowserStream
import com.ahcrazy.video2.ui.downloads.DownloadsScreen
import com.ahcrazy.video2.ui.library.LibraryScreen
import com.ahcrazy.video2.ui.magic.MagicSearchScreen
import com.ahcrazy.video2.ui.magic.MagicSearchState
import com.ahcrazy.video2.ui.player.PlayerScreen
import com.ahcrazy.video2.ui.settings.SettingsScreen
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.Video2Theme
import com.ahcrazy.video2.ui.theme.Video2Appearance
import com.ahcrazy.video2.ui.theme.GalaxySky
import com.ahcrazy.video2.ui.theme.KadrSplash
import com.ahcrazy.video2.ui.theme.screenEnter
import com.ahcrazy.video2.ui.translate.ConversionScreen
import com.ahcrazy.video2.ui.dubbing.DubbingControlScreen
import com.ahcrazy.video2.ui.dubbing.DubbingSheet
import com.ahcrazy.video2.ui.translate.SubtitleReviewScreen
import com.ahcrazy.video2.ui.translate.TranslateScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun Video2Root() {
    val activity = LocalContext.current as android.app.Activity
    val app = activity.app()
    val lang by app.settings.lang.collectAsStateWithLifecycle(initialValue = "ar")
    val ar = lang != "en"
    val appearance by app.settings.appearance.collectAsStateWithLifecycle(initialValue = "galaxy")
    var tab by rememberSaveable { mutableStateOf(AppTab.BROWSER) }
    val tabState = rememberSaveableStateHolder()
    // "Is a password set" comes from a plain flag, so the first frame does not wait for the Keystore (opening the encrypted store takes a
    // noticeable moment). On the first start after an update the flag does not exist yet: the encrypted store is asked once, off the
    // main thread, and nothing is shown behind the splash until the answer is in.
    val savedLockFlag = remember { app.settings.appPasswordFlag() }
    var lockKnown by remember { mutableStateOf(savedLockFlag != null) }
    var locked by remember { mutableStateOf(savedLockFlag ?: false) }
    LaunchedEffect(Unit) {
        if (!lockKnown) {
            locked = withContext(Dispatchers.IO) { app.settings.refreshAppPasswordFlag() }
            lockKnown = true
        }
    }
    val unlocked = lockKnown && !locked
    var playingVideo by remember { mutableStateOf<SavedVideo?>(null) }
    var startAtSec by remember { mutableStateOf<Double?>(null) }
    var playingStream by remember { mutableStateOf<BrowserStream?>(null) }
    val browserStore = remember(app) { BrowserSessionStore(app) }
    // Own live WebViews above all app tabs. If Android recreates the Activity, restore addresses
    // before mounting the browser; the new WebView loads the page only when the tab is visible.
    val browser by produceState<BrowserSession?>(null, browserStore) {
        val pages = withContext(Dispatchers.IO) { browserStore.load() }
        value = BrowserSession(pages)
    }
    val session = browser
    val magicSearch = remember { MagicSearchState() }
    DisposableEffect(session) { onDispose { session?.destroy() } }
    LaunchedEffect(session) {
        if (session != null) snapshotFlow { session.pages() }.collect(browserStore::save)
    }
    fun selectTab(next: AppTab) {
        if (tab == AppTab.BROWSER && next != tab) session?.pages()?.let(browserStore::save)
        tab = next
    }
    var browserUrl by remember { mutableStateOf<String?>(null) }
    var browserRecovery by remember { mutableStateOf<DownloadJob?>(null) }
    var translatePreselect by remember { mutableStateOf<SavedVideo?>(null) }
    var reviewJob by remember { mutableStateOf<TranslationJob?>(null) }
    var dubTarget by remember { mutableStateOf<SavedVideo?>(null) }
    var apiKeyRequest by remember { mutableStateOf<String?>(null) }
    var showConvert by remember { mutableStateOf(false) }
    var showDubControl by remember { mutableStateOf(false) }
    var dubPreferGemini by remember { mutableStateOf(false) }
    var dubAutoStart by remember { mutableStateOf(false) }
    val autoResumeId by com.ahcrazy.video2.data.dubbing.DubAutoResume.pending.collectAsState()
    LaunchedEffect(autoResumeId) {
        val id = autoResumeId ?: return@LaunchedEffect
        com.ahcrazy.video2.data.dubbing.DubAutoResume.pending.value = null
        app.library.byId(id)?.let { dubPreferGemini = true; dubAutoStart = true; showDubControl = false; dubTarget = it }
    }
    val playRequest by com.ahcrazy.video2.data.dubbing.DubAutoResume.play.collectAsState()
    LaunchedEffect(playRequest) {
        val id = playRequest ?: return@LaunchedEffect
        com.ahcrazy.video2.data.dubbing.DubAutoResume.play.value = null
        app.library.byId(id)?.let { dubTarget = null; startAtSec = null; playingStream = null; playingVideo = it }
    }
    // A film another app handed over is in the library now: show the library (not over a video being watched, the message says it is in).
    val filmArrived by com.ahcrazy.video2.core.util.IncomingFile.libraryWanted.collectAsState()
    LaunchedEffect(filmArrived) {
        if (!filmArrived) return@LaunchedEffect
        com.ahcrazy.video2.core.util.IncomingFile.libraryWanted.value = false
        if (playingVideo == null && playingStream == null && dubTarget == null) selectTab(AppTab.LIBRARY)
    }
    val scope = rememberCoroutineScope()
    var splash by rememberSaveable { mutableStateOf(true) }
    // Which screen the frame statistics (`perf:` lines of the diagnostics log) belong to.
    val screenName = when {
        splash -> "splash"
        !unlocked -> "lock"
        dubTarget != null -> "dubsheet"
        playingVideo != null || playingStream != null -> "player"
        reviewJob != null -> "review"
        showConvert -> "convert"
        showDubControl -> "dubcontrol"
        else -> tab.name.lowercase()
    }
    LaunchedEffect(screenName) { withContext(Dispatchers.Default) { PerfTrace.setScreen(screenName) } }

    Video2Theme(rtl = ar, appearance = Video2Appearance.fromStored(appearance)) {
        Box(Modifier.fillMaxSize()) {
            // The sky moves only where it can be seen: the player, the browser, the lock, the splash and the screens opened over the tabs
            // cover it, and a movement behind them would still make the display draw 15 frames a second.
            GalaxySky(Modifier.fillMaxSize(), animate = screenName == tab.name.lowercase() && tab != AppTab.BROWSER)
            if (unlocked) UpdatePrompt(ar)
            when {
                !lockKnown -> Unit
                locked -> LockScreen(ar, onUnlock = { locked = false })
                playingVideo != null || playingStream != null -> Box(Modifier.fillMaxSize().screenEnter(fade = false)) { androidx.compose.runtime.key(playingVideo?.id) { PlayerScreen(
                    video = playingVideo, streamUrl = playingStream?.media?.url, streamTitle = playingStream?.media?.title, ar = ar,
                    streamKind = playingStream?.media?.kind, streamAuth = playingStream?.auth,
                    startAtSec = startAtSec, onBack = { playingVideo = null; playingStream = null; startAtSec = null },
                    onEnded = playingVideo?.let { v -> com.ahcrazy.video2.core.util.NextEpisode.after(v, app.library.videos.value) }
                        ?.let { next -> { startAtSec = null; playingVideo = next } }) } }
                reviewJob != null -> Box(Modifier.fillMaxSize().screenEnter()) { BackHandler { reviewJob = null }; SubtitleReviewScreen(reviewJob!!, ar) { reviewJob = null } }
                showConvert -> Box(Modifier.fillMaxSize().screenEnter()) { BackHandler { showConvert = false }; ConversionScreen(ar) { showConvert = false } }
                showDubControl -> Box(Modifier.fillMaxSize().screenEnter()) { BackHandler { showDubControl = false }; DubbingControlScreen(ar, sheetOpen = dubTarget != null, onBack = { showDubControl = false },
                    onContinue = { video, gemini ->
                        dubPreferGemini = gemini
                        // A dub the user already agreed to (consent saved on the last Gemini dub) carries on by itself.
                        dubAutoStart = gemini && (com.ahcrazy.video2.data.dubbing.HeadlessOptions.load(app) != null || com.ahcrazy.video2.data.dubbing.OfflineNow.isFor(video.id))
                        dubTarget = video },
                    onRunAll = { videos -> com.ahcrazy.video2.data.dubbing.DubAutoResume.runAll(app, videos.map { it.id }) },
                    onPlay = { playingVideo = it }) }
                else -> AppTabs(tab, lang, tabState, onSelect = ::selectTab,
                    immersive = tab == AppTab.BROWSER && session?.current?.fullscreen != null) { active ->
                    when (active) {
                        AppTab.BROWSER -> if (session == null) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(if (ar) "بنرجّع صفحة المتصفح…" else "Restoring the browser…", color = V2.TextDim)
                            }
                        } else BrowserScreen(ar, session, browserUrl, { browserUrl = null }, onPlayStream = { playingStream = it },
                            onOpenDownloads = { selectTab(AppTab.DOWNLOADS) }, recoverFrom = browserRecovery, onConsumeRecovery = { browserRecovery = null })
                        AppTab.LIBRARY -> LibraryScreen(ar,
                            onPlay = { playingVideo = it },
                            onPlayAt = { video, seconds -> startAtSec = seconds; playingVideo = video },
                            onTranslate = { translatePreselect = it; tab = AppTab.TRANSLATE },
                            onReview = { v ->
                                app.translations.jobs.value.firstOrNull { it.videoId == v.id }?.let { reviewJob = it }
                            },
                            onDub = { dubPreferGemini = false; dubTarget = it },
                            onDubControl = { showDubControl = true },
                            onOpenDownloads = { tab = AppTab.DOWNLOADS },
                            onConvert = { showConvert = true })
                        AppTab.TRANSLATE -> TranslateScreen(ar, translatePreselect, { translatePreselect = null }, onReviewJob = { reviewJob = it })
                        AppTab.DOWNLOADS -> DownloadsScreen(ar, onOpenSource = { job -> browserRecovery = job; tab = AppTab.BROWSER },
                            onOpenLibrary = { tab = AppTab.LIBRARY })
                        AppTab.SETTINGS -> SettingsScreen(ar, onLangChange = { code -> scope.launch { app.settings.setLang(code) } },
                            onLockNow = { locked = true }, apiKeyRequest = apiKeyRequest, onApiKeyRequestHandled = { apiKeyRequest = null })
                        AppTab.MAGIC -> MagicSearchScreen(ar, magicSearch, scope,
                            onPlayStream = { u, t -> playingStream = BrowserStream(DetectedMedia(u, t, MediaKind.infer(u, null)), DownloadAuth.default) },
                            onOpenInBrowser = { u -> browserUrl = u; tab = AppTab.BROWSER }, onOpenDownloads = { tab = AppTab.DOWNLOADS })
                    }
                }
            }
            IncomingLinkHost(ar, active = unlocked, bannerAllowed = unlocked && playingVideo == null && playingStream == null,
                onOpenBrowser = { url -> browserUrl = url; tab = AppTab.BROWSER; playingVideo = null; playingStream = null },
                onOpenDownloads = { tab = AppTab.DOWNLOADS })
            if (splash) KadrSplash {
                splash = false
                PerfTrace.mark("splash gone")
                PerfTrace.reportStart(com.ahcrazy.video2.BuildConfig.BUILD_REF)
                activity.reportFullyDrawn()
            }
            if (unlocked) dubTarget?.let { v -> androidx.compose.runtime.key(v.id) {
                DubbingSheet(v, ar, onOpenSettings = { dubTarget = null; showDubControl = false; selectTab(AppTab.SETTINGS) },
                    onOpenGeminiSettings = { dubTarget = null; showDubControl = false; apiKeyRequest = "gemini"; selectTab(AppTab.SETTINGS) },
                    preferGemini = dubPreferGemini, autoStart = dubAutoStart) {
                    dubTarget = null; dubAutoStart = false
                    // A dub running in the background keeps its series queue; closing the sheet only hides it.
                    if (!com.ahcrazy.video2.data.dubbing.DubBackground.anyRunning())
                        com.ahcrazy.video2.data.dubbing.DubAutoResume.queue.value = emptyList()
                }
                }
            }
        }
    }
}

@Composable
private fun LockScreen(ar: Boolean, onUnlock: () -> Unit) {
    val activity = LocalContext.current as android.app.Activity
    val app = activity.app()
    var pw by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(V2.Bg)) {
        Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.Lock, null, tint = V2.Accent, modifier = Modifier.size(52.dp))
            Text(if (ar) "التطبيق مقفل" else "App is locked", fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
            OutlinedTextField(pw, { pw = it; error = false },
                placeholder = { Text(if (ar) "كلمة السر" else "Password") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 18.dp))
            if (error) Text(if (ar) "كلمة السر غير صحيحة" else "Wrong password", color = V2.Accent, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            Button(onClick = { if (app.settings.checkAppPassword(pw)) onUnlock() else error = true },
                enabled = pw.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                Text(if (ar) "دخول" else "Unlock")
            }
            Spacer(Modifier.height(30.dp))
            Text(if (ar) "كادر" else "Kadr", color = V2.TextDim, fontSize = 11.sp)
        }
    }
}
