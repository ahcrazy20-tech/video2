package com.ahcrazy.video2.ui.browser

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.media.BrowserAdMode
import com.ahcrazy.video2.core.media.BrowserAdRules
import com.ahcrazy.video2.core.media.httpMediaUrl
import com.ahcrazy.video2.core.media.isYouTubePage
import com.ahcrazy.video2.core.media.manifestKind
import com.ahcrazy.video2.core.media.YouTubeVideo
import com.ahcrazy.video2.core.model.DetectedMedia
import com.ahcrazy.video2.core.model.DownloadJob
import com.ahcrazy.video2.core.model.HlsVariant
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.data.PeerTubeVideo
import com.ahcrazy.video2.data.SubtitleCatalog
import com.ahcrazy.video2.data.ResolverType
import com.ahcrazy.video2.data.SmartCandidate
import com.ahcrazy.video2.data.SmartDownloadRequest
import com.ahcrazy.video2.data.isSmartCandidate
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserScreen(
    ar: Boolean, session: BrowserSession, openUrl: String?, onConsumeOpenUrl: () -> Unit,
    onPlayStream: (BrowserStream) -> Unit, onOpenDownloads: () -> Unit = {},
    recoverFrom: DownloadJob? = null, onConsumeRecovery: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val app = (ctx as android.app.Activity).app()
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val tab = session.current
    val snackbars = remember { SnackbarHostState() }
    val filterAds by app.settings.adBlockFilterVideoAds.collectAsStateWithLifecycle(initialValue = true)
    val adMode by app.settings.browserAdMode.collectAsStateWithLifecycle(initialValue = null)
    val adPaused = tab.adBlockPaused
    val effectiveAdMode = adMode ?: tab.savedAdMode
    val preferredHeight by app.settings.downloadMaxHeight.collectAsStateWithLifecycle(initialValue = 0)
    var shown by remember { mutableStateOf("") }
    var recovering by remember { mutableStateOf(false) }
    var external by remember { mutableStateOf<ExternalVideoChoice?>(null) }
    val captureRevision = tab.captureRevision
    var smart by remember(tab.id, captureRevision) { mutableStateOf<SmartDownloadRequest?>(null) }
    var smartFromCapture by remember { mutableStateOf(false) }
    val fullscreen = tab.fullscreen
    var qualityFor by remember(tab.id, captureRevision) { mutableStateOf<String?>(null) }
    var checkingUrls by remember(tab.id, captureRevision) { mutableStateOf(emptyList<String>()) }
    val library = remember { BrowserLibrary(ctx) }
    var menuOpen by remember { mutableStateOf(false) }
    var pasteUrl by remember { mutableStateOf("") }
    var pasteTitle by remember { mutableStateOf("") }
    val assets = ctx.applicationContext.assets
    val browserFiles by produceState<Triple<String, BrowserAdRules, String>?>(null, assets) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            fun read(name: String) = assets.open(name).bufferedReader().use { it.readText() }
            fun hosts(name: String) = assets.open(name).bufferedReader().use { it.readLines() }
            Triple(read("extractor.js"), BrowserAdRules(hosts("adblock_hosts.txt"), hosts("adblock_strict_hosts.txt")),
                read("adblock_strict.js"))
        }
    }
    val detected by remember(tab, filterAds) {
        derivedStateOf { rankSources(tab.detected.filter { !filterAds || !it.fromAd }) }
    }

    val currentPlan = remember(tab.url, detected, tab.drm) {
        if (tab.drm.isProtected) null else captureSmartPlan(tab.url, detected)
    }

    fun startSmart(item: DetectedMedia? = null, fromCapture: Boolean = true) {
        if (tab.drm.isProtected || smart != null) return
        val plan = captureSmartPlan(tab.url, detected, item) ?: return
        focus.clearFocus()
        shown = ""
        qualityFor = null
        checkingUrls = emptyList()
        smartFromCapture = fromCapture
        smart = SmartDownloadRequest(plan.video, item?.title ?: plan.media.firstOrNull()?.title ?: tab.title,
            direct = plan.media.map { SmartCandidate(it, tab.auth(it)) }, peerTube = plan.peerTube)
    }

    LaunchedEffect(tab.url, tab.title, tab.loading) { if (!tab.loading && tab.url.isNotBlank() && tab.failure == null) library.visit(tab.url, tab.title) }
    BackHandler(enabled = fullscreen != null || tab.findOpen || tab.canGoBack) {
        when {
            fullscreen != null -> tab.exitFullscreen()
            tab.findOpen -> tab.closeFind()
            else -> tab.goBack()
        }
    }
    LaunchedEffect(openUrl) {
        if (!openUrl.isNullOrBlank()) { session.current.open(openUrl); onConsumeOpenUrl() }
    }
    LaunchedEffect(recoverFrom) {
        val job = recoverFrom ?: return@LaunchedEffect
        val provider = ResolverType.forMedia(job.media)
        val watch = YouTubeVideo.fromMedia(job.media)
        val peerTube = PeerTubeVideo.parse(job.media.publicPageUrl ?: job.media.pageUrl)
        if ((watch != null || peerTube != null) && !job.media.drm.isProtected &&
            (provider != null || peerTube != null || job.problem?.needsNewLink == true) && job.httpStatus !in setOf(401, 429)) {
            shown = ""
            smartFromCapture = false
            smart = SmartDownloadRequest(watch, job.media.title,
                excludedUrls = setOfNotNull(job.media.url, job.media.joinedTracks?.audioUrl), replaceFailedId = job.id,
                skipJoinedTracks = job.media.joinedTracks != null, peerTube = peerTube)
            onConsumeRecovery()
            return@LaunchedEffect
        }
        val page = job.media.pageUrl ?: job.media.requestReferer
        val sourceTab = page?.let(session::reopenSource)
        if (sourceTab != null) {
            // A manually selected HLS variant failing does not make the parent master unavailable.
            if (job.preferredVariantUrl == null) sourceTab.noteDownloadFailure(job.media.url, job.problem, job.httpStatus)
            if (sourceTab.detected.isNotEmpty() || watch != null) {
                recovering = true
                shown = "capture"
                sourceTab.rescan()
            }
        }
        onConsumeRecovery()
    }
    LaunchedEffect(tab.id, captureRevision, shown, checkingUrls) {
        if (shown != "capture" || checkingUrls.isEmpty()) return@LaunchedEffect
        val slots = Semaphore(3)
        tab.detected.filter { !it.drm.isProtected && it.url in checkingUrls }.map { candidate ->
            async {
                slots.withPermit {
                    val result = app.downloads.probe(candidate, tab.auth(candidate), preferredHeight.takeIf { it > 0 })
                    if (tab.captureRevision == captureRevision && tab.detected.any { it.url == candidate.url }) tab.ingest(result)
                }
            }
        }.awaitAll()
        checkingUrls = emptyList()
    }

    fun verify(url: String?) {
        if (checkingUrls.isNotEmpty()) return
        checkingUrls = if (url != null) listOf(url) else verificationQueue(detected)
    }

    fun queued() {
        scope.launch {
            if (snackbars.showSnackbar(if (ar) "اتضاف لقائمة التحميلات" else "Added to Downloads",
                actionLabel = if (ar) "التحميلات" else "Downloads", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) onOpenDownloads()
        }
    }

    fun download(item: DetectedMedia, variant: HlsVariant? = null, auto: Boolean = false) {
        val current = tab.detected.firstOrNull { it.url == item.url } ?: return
        if (!current.canDownload) return
        if (!current.downloadChecked()) { verify(current.url); return }
        val maxHeight = variant?.height ?: preferredHeight.takeIf { it > 0 && !auto }
        val job = app.downloads.enqueue(current, tab.auth(current), maxHeight, variant?.url, variant?.let { it.audioGroup.orEmpty() })
        shown = ""
        qualityFor = null
        checkingUrls = emptyList()
        recovering = false
        if (job.state.isBusy) queued()
    }

    fun play(item: DetectedMedia) {
        val current = tab.detected.firstOrNull { it.url == item.url } ?: return
        if (!current.canPlay) return
        shown = ""
        onPlayStream(BrowserStream(current, tab.auth(current)))
    }

    fun shareLink() {
        val link = httpMediaUrl(tab.url)?.toString() ?: return
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_TEXT, link).putExtra(android.content.Intent.EXTRA_SUBJECT, tab.title)
        runCatching { ctx.startActivity(android.content.Intent.createChooser(send, null)) }
    }

    fun openInOtherBrowser() {
        val link = httpMediaUrl(tab.url)?.toString() ?: return
        val opened = runCatching {
            ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link)))
        }.isSuccess
        if (!opened) scope.launch { snackbars.showSnackbar(if (ar) "مفيش تطبيق يفتح الرابط" else "No app can open this link") }
    }

    fun submitAddress() {
        if (tab.address.isBlank()) return
        focus.clearFocus()
        if (!tab.open(tab.address)) scope.launch {
            snackbars.showSnackbar(if (ar) "اكتب رابط HTTP أو HTTPS صالح، أو كلمة للبحث." else "Enter a valid HTTP or HTTPS URL, or a search term.")
        }
    }

    Box(Modifier.fillMaxSize().background(V2.Bg)) {
        Column(Modifier.fillMaxSize()) {
            if (fullscreen == null) Surface(color = V2.Bg) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = tab::goBack, enabled = tab.canGoBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, if (ar) "رجوع" else "Back", tint = if (tab.canGoBack) Color.White else V2.TextDim)
                        }
                        IconButton(onClick = tab::goForward, enabled = tab.canGoForward) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, if (ar) "للأمام" else "Forward", tint = if (tab.canGoForward) Color.White else V2.TextDim)
                        }
                        OutlinedTextField(tab.address, { tab.address = it },
                            placeholder = { Text(if (ar) "بحث أو رابط" else "Search or URL", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            singleLine = true, modifier = Modifier.weight(1f).testTag("browser.address"),
                            shape = RoundedCornerShape(21.dp),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.ContentOrLtr),
                            colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = V2.CardSoft, unfocusedContainerColor = V2.Card,
                                unfocusedBorderColor = V2.Outline),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { submitAddress() }),
                            trailingIcon = {
                                IconButton(onClick = { submitAddress() }, enabled = tab.address.isNotBlank(), modifier = Modifier.testTag("browser.go")) {
                                    Icon(Icons.Filled.Search, if (ar) "فتح الرابط أو البحث" else "Open URL or search")
                                }
                            })
                        IconButton(onClick = tab::reload, enabled = tab.url.isNotBlank()) {
                            Icon(Icons.Filled.Refresh, if (ar) "تحديث" else "Reload", tint = if (tab.url.isNotBlank()) Color.White else V2.TextDim)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 5.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(onClick = { focus.clearFocus(); recovering = false; shown = "capture"; tab.rescan() },
                            modifier = Modifier.weight(1f).testTag("browser.capture"), contentPadding = PaddingValues(horizontal = 12.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = V2.Mint.copy(alpha = .14f), contentColor = V2.Mint)) {
                            Icon(Icons.Filled.Radar, null, Modifier.size(19.dp)); Spacer(Modifier.width(6.dp))
                            Text(if (ar) "الالتقاط" else "Capture", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (detected.isNotEmpty()) {
                                Spacer(Modifier.width(6.dp))
                                Badge(containerColor = V2.Mint, contentColor = V2.Bg) { Text("${detected.size}") }
                            }
                        }
                        if (currentPlan != null) IconButton(onClick = { startSmart(fromCapture = false) },
                            modifier = Modifier.testTag("browser.smartDownload")) {
                            Icon(Icons.Filled.CloudDownload, if (ar) "تحميل ذكي" else "Smart download", tint = V2.Mint)
                        }
                        BadgedBox(badge = { SubtitleCatalog.tracks(tab.url).size.let { if (it > 0) Badge(containerColor = V2.Mint, contentColor = V2.Bg) { Text("$it") } } }) {
                            IconButton(onClick = { focus.clearFocus(); shown = "subs"; tab.rescan() }, modifier = Modifier.testTag("browser.subtitles")) {
                                Icon(Icons.Filled.Subtitles, if (ar) "الترجمات" else "Subtitles", tint = V2.Gold)
                            }
                        }
                        IconButton(onClick = { shown = "paste" }) { Icon(Icons.Filled.ContentPaste, if (ar) "تحميل رابط مباشر" else "Direct download", tint = V2.Sky) }
                        BadgedBox(badge = { if (session.tabs.size > 1) Badge(containerColor = V2.CardSoft) { Text("${session.tabs.size}") } }) {
                            IconButton(onClick = { shown = "tabs" }) { Icon(Icons.Filled.Tab, if (ar) "التبويبات" else "Tabs") }
                        }
                        if (tab.url.isNotBlank()) {
                            val starred = library.isBookmarked(tab.url)
                            IconButton(onClick = {
                                val added = library.toggleBookmark(tab.url, tab.title)
                                scope.launch { snackbars.showSnackbar(if (added) (if (ar) "اتحفظت في المفضلة" else "Bookmarked") else if (ar) "اتشالت من المفضلة" else "Bookmark removed") }
                            }) { Icon(if (starred) Icons.Filled.Star else Icons.Filled.StarBorder, if (ar) "مفضلة" else "Bookmark", tint = if (starred) V2.Gold else Color.White) }
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("browser.menu")) { Icon(Icons.Filled.MoreVert, if (ar) "المزيد" else "More") }
                            DropdownMenu(menuOpen, { menuOpen = false }) {
                                DropdownMenuItem(text = { Text(if (ar) "السجل" else "History") }, leadingIcon = { Icon(Icons.Filled.History, null) }, onClick = { menuOpen = false; shown = "history" })
                                DropdownMenuItem(text = { Text(if (ar) "المفضلة" else "Bookmarks") }, leadingIcon = { Icon(Icons.Filled.Star, null) }, onClick = { menuOpen = false; shown = "bookmarks" })
                                DropdownMenuItem(text = { Text(if (ar) "تبويب جديد" else "New tab") }, leadingIcon = { Icon(Icons.Filled.Add, null) }, onClick = { menuOpen = false; session.add() })
                                if (tab.url.isNotBlank()) DropdownMenuItem(text = { Text(if (ar) "نسخ الرابط" else "Copy link") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = {
                                    menuOpen = false
                                    (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                        .setPrimaryClip(android.content.ClipData.newPlainText("url", tab.url))
                                    scope.launch { snackbars.showSnackbar(if (ar) "اتنسخ الرابط" else "Link copied") }
                                })
                                if (tab.url.isNotBlank() && tab.failure == null) DropdownMenuItem(
                                    text = { Text(if (ar) "بحث في الصفحة" else "Find in page") },
                                    leadingIcon = { Icon(Icons.Filled.FindInPage, null) },
                                    onClick = { menuOpen = false; tab.openFind() }, modifier = Modifier.testTag("browser.menu.find"))
                                if (tab.url.isNotBlank()) DropdownMenuItem(
                                    text = { Text(if (ar) "موقع سطح المكتب" else "Desktop site") },
                                    leadingIcon = { Icon(Icons.Filled.DesktopWindows, null) },
                                    trailingIcon = { if (tab.desktopSite) Icon(Icons.Filled.Check, null, tint = V2.Mint) },
                                    onClick = { menuOpen = false; tab.toggleDesktopSite() }, modifier = Modifier.testTag("browser.menu.desktop"))
                                if (httpMediaUrl(tab.url) != null) {
                                    DropdownMenuItem(text = { Text(if (ar) "مشاركة الرابط" else "Share link") },
                                        leadingIcon = { Icon(Icons.Filled.Share, null) }, onClick = { menuOpen = false; shareLink() })
                                    DropdownMenuItem(text = { Text(if (ar) "فتح في متصفح تاني" else "Open in another browser") },
                                        leadingIcon = { Icon(Icons.Filled.OpenInBrowser, null) }, onClick = { menuOpen = false; openInOtherBrowser() })
                                }
                            }
                        }
                        if (tab.url.isNotBlank()) {
                            IconButton(onClick = { shown = "adblock" }, modifier = Modifier.testTag("browser.shield")) {
                                Icon(Icons.Filled.Shield, if (ar) "مانع الإعلانات" else "Ad blocker",
                                    tint = if (effectiveAdMode == BrowserAdMode.OFF || adPaused) V2.TextDim else V2.Accent)
                            }
                        }
                    }
                    if (tab.findOpen) BrowserFindBar(ar, tab)
                    if (tab.loading) LinearProgressIndicator(progress = { tab.progress.coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = V2.Mint)
                    else HorizontalDivider(color = V2.Outline)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                if (tab.url.isBlank()) {
                    BrowserHome(ar, library, onOpen = { focus.clearFocus(); tab.open(it) }, onDirect = { shown = "paste" },
                        onHistory = { shown = "history" }, onBookmarks = { shown = "bookmarks" })
                } else {
                    if (browserFiles == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    // The native view is clipped to the page; it never covers Compose's toolbars or tab buttons.
                    key(tab.id) {
                        AndroidView(
                            factory = { c -> FrameLayout(c).apply { clipChildren = true; clipToPadding = true } },
                            modifier = Modifier.fillMaxSize().testTag("browser.viewport"),
                            onReset = null,
                            onRelease = tab::unmount,
                            update = { box -> browserFiles?.let { (script, rules, css) -> tab.mount(box, script, rules, css, adMode) } }
                        )
                    }
                    tab.failure?.let { BrowserFailure(ar, it, onRetry = tab::reload, onHome = tab::goHome) }
                    if (fullscreen != null) {
                        key(fullscreen.view) {
                            AndroidView(
                                factory = { c -> FrameLayout(c).apply { setBackgroundColor(android.graphics.Color.BLACK) } },
                                modifier = Modifier.fillMaxSize(), onReset = null,
                                onRelease = { it.removeAllViews() },
                                update = { box ->
                                    val custom = fullscreen.view
                                    if (custom.parent !== box) {
                                        (custom.parent as? ViewGroup)?.removeView(custom)
                                        box.addView(custom, FrameLayout.LayoutParams(-1, -1))
                                    }
                                }
                            )
                        }
                        Row(Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(16.dp))
                            .background(Color.Black.copy(alpha = .70f))) {
                            IconButton(onClick = { recovering = false; shown = "capture"; tab.rescan() }) { Icon(Icons.Filled.Radar, if (ar) "الالتقاط" else "Capture", tint = V2.Mint) }
                            IconButton(onClick = tab::exitFullscreen) { Icon(Icons.Filled.FullscreenExit, if (ar) "خروج من ملء العرض" else "Exit full screen", tint = Color.White) }
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter))
    }

    if (shown == "capture") {
        val quality = detected.firstOrNull { it.url == qualityFor }
        val peerTube = currentPlan?.peerTube != null
        CaptureSheet(ar, tab.url, if (peerTube) emptyList() else detected, if (peerTube) CaptureMessage(
            if (ar) "تنزيل من PeerTube" else "Download from PeerTube",
            if (ar) "استخدم تحميل ذكي لعرض النسخ اللي صاحب الفيديو أتاحها." else "Smart Download shows the renditions the uploader made available.") else captureMessage(ar, tab.url, tab.playbackHint, tab.drm.isProtected, tab.detected.size - detected.size),
            checkingUrls.isNotEmpty(), quality, preferredHeight, recovering = recovering,
            onClose = { shown = ""; recovering = false; qualityFor = null; checkingUrls = emptyList() },
            onScan = tab::rescan, onVerify = ::verify, onPlay = ::play, onDownload = ::download,
            onQuality = {
                qualityFor = it?.url
                if (it != null && !it.downloadChecked()) verify(it.url)
            },
            onYoutubeHelp = {
                shown = ""; checkingUrls = emptyList()
                session.add(); session.current.open("https://support.google.com/youtube/answer/56100")
            }, onSmart = if (tab.drm.isProtected) null else { item -> startSmart(item) },
            smartPrimary = currentPlan != null,
            onExternal = if (tab.drm.isProtected || peerTube) null else { item ->
                val selected = YouTubeVideo.forCapture(tab.url, detected, item)
                shown = ""
                qualityFor = null
                checkingUrls = emptyList()
                external = ExternalVideoChoice(selected, item?.title)
            })
    }

    smart?.let { request ->
        SmartDownloadDialog(ar, request, preferredHeight, pageUrl = tab.url,
            onClose = { smart = null; if (smartFromCapture) shown = "capture" },
            onQueued = { smart = null; shown = ""; recovering = false; onOpenDownloads() },
            onManual = request.video?.let { video -> { smart = null; external = ExternalVideoChoice(video, request.title) } },
            onDirectChecked = { checked ->
                if (tab.captureRevision == captureRevision && tab.detected.any { it.url == checked.url }) tab.ingest(checked)
            })
    }

    external?.let { choice ->
        ExternalDownloadSheet(ar, choice, preferredHeight, onClose = { external = null; shown = "capture" }, onDownload = { media ->
            val job = app.downloads.enqueue(media, maxHeight = preferredHeight.takeIf { it > 0 })
            external = null
            shown = ""
            recovering = false
            if (job.state.isBusy) queued() else onOpenDownloads()
        })
    }

    if (shown == "history") HistorySheet(ar, library, onOpen = { shown = ""; tab.open(it) }, onClose = { shown = "" })
    if (shown == "bookmarks") BookmarksSheet(ar, library, onOpen = { shown = ""; tab.open(it) }, onClose = { shown = "" })
    if (shown == "adblock") {
        AlertDialog(onDismissRequest = { shown = "" }, title = { Text(if (ar) "مانع الإعلانات" else "Ad blocker") },
            text = { Text(when {
                effectiveAdMode == BrowserAdMode.OFF -> if (ar) "الحجب مقفول من الإعدادات." else "Blocking is off in Settings."
                adPaused -> if (ar) "الحجب متوقف في التبويب ده بس. تفعيله هيعيد تحميل الصفحة." else
                    "Blocking is paused in this tab only. Resuming it reloads the page."
                effectiveAdMode == BrowserAdMode.STRICT -> if (ar) "صارم: بيحجب شبكات إعلان أكتر، وبعض مساحات الإعلان، والنوافذ الجديدة. لو الموقع ما اشتغلش، وقّفه في التبويب ده." else
                    "Strict: blocks more ad networks, some ad slots and new windows. Pause it in this tab if the site stops working."
                else -> if (ar) "متوازن: بيحجب طلبات وتحويلات لنطاقات إعلانية معروفة. لو الموقع ما اشتغلش، وقّفه في التبويب ده." else
                    "Balanced: blocks requests and navigations to known ad hosts. Pause it in this tab if the site stops working."
            }) },
            confirmButton = {
                if (effectiveAdMode != BrowserAdMode.OFF) TextButton(onClick = {
                    shown = ""; tab.adBlockPaused = !adPaused
                }) { Text(if (adPaused) (if (ar) "فعّل الحجب" else "Resume blocking") else if (ar) "وقّف في التبويب ده" else "Pause in this tab") }
            }, dismissButton = { TextButton(onClick = { shown = "" }) { Text(if (ar) "إغلاق" else "Close") } })
    }
    if (shown == "subs") {
        ModalBottomSheet(onDismissRequest = { shown = "" }) {
            Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (ar) "التقاط الترجمات" else "Capture subtitles", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                SubtitlePicker(ar, tab.url, onRescan = tab::rescan)
            }
        }
    }
    if (shown == "tabs") {
        ModalBottomSheet(onDismissRequest = { shown = "" }) {
            Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 22.dp)) {
                Text(if (ar) "التبويبات" else "Tabs", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                LazyColumn(Modifier.heightIn(max = 430.dp)) {
                    items(session.tabs, key = { it.id }) { item ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (item.id == session.currentId) V2.CardSoft else V2.Card)
                            .clickable { session.currentId = item.id; shown = "" }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.title, fontSize = 13.sp, maxLines = 1)
                                Text(item.url, fontSize = 11.sp, color = V2.TextDim, maxLines = 1)
                            }
                            IconButton(onClick = { session.close(item) }) { Icon(Icons.Filled.Close, if (ar) "إغلاق التبويب" else "Close tab", tint = V2.Accent) }
                        }
                    }
                }
                Button(onClick = { session.add(); shown = "" }, Modifier.fillMaxWidth()) { Text(if (ar) "تبويب جديد" else "New tab") }
            }
        }
    }
    if (shown == "paste") {
        val target = httpMediaUrl(pasteUrl.trim())
        AlertDialog(onDismissRequest = { shown = "" }, title = { Text(if (ar) "تحميل من رابط مباشر" else "Download from a direct link") },
            text = {
                Column {
                    OutlinedTextField(pasteUrl, { pasteUrl = it }, label = { Text("HTTP / HTTPS") }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
                    OutlinedTextField(pasteTitle, { pasteTitle = it }, label = { Text(if (ar) "العنوان (اختياري)" else "Title (optional)") }, singleLine = true)
                    Text(if (ar) "الصق رابط ملف فيديو أو بث HLS، مش عنوان صفحة المشاهدة." else "Paste a media file or HLS URL, not the watch page.", color = V2.TextDim)
                }
            },
            confirmButton = { TextButton(enabled = target != null, onClick = {
                if (target != null) {
                    val captured = tab.detected.firstOrNull { it.url == target.toString() }
                    val page = (target.isYouTubePage() || PeerTubeVideo.parse(target.toString()) != null) && target.manifestKind() == null && captured == null
                    if (page) {
                        shown = ""
                        tab.open(target.toString())
                    } else if (captured?.kind == MediaKind.HLS || MediaKind.infer(target.toString(), null) == MediaKind.HLS) {
                        val stream = captured ?: DetectedMedia(target.toString(), pasteTitle.ifBlank { "HLS" }, MediaKind.HLS,
                            pageUrl = tab.url.ifBlank { null }, extractionMethod = "manual")
                        if (captured == null) tab.ingest(stream)
                        pasteUrl = ""; pasteTitle = ""; shown = "capture"; recovering = false
                        qualityFor = stream.url
                        if (!stream.downloadChecked()) verify(stream.url)
                    } else {
                        val maxHeight = preferredHeight.takeIf { it > 0 }
                        val job = if (captured != null) app.downloads.enqueue(captured.copy(title = pasteTitle.ifBlank { captured.title }), tab.auth(captured), maxHeight)
                            else app.downloads.enqueueManual(target.toString(), pasteTitle, tab.url.ifBlank { null }, tab.auth(targetUrl = target.toString()), maxHeight)
                        pasteUrl = ""; pasteTitle = ""; shown = ""
                        if (job.state.isBusy) queued() else onOpenDownloads()
                    }
                }
            }) {
                val detectedTarget = detected.firstOrNull { it.url == target?.toString() }
                Text(when {
                    target != null && (target.isYouTubePage() || PeerTubeVideo.parse(target.toString()) != null) && target.manifestKind() == null && detectedTarget == null ->
                        if (ar) "افتح صفحة المشاهدة" else "Open watch page"
                    detectedTarget?.kind == MediaKind.HLS || target != null && MediaKind.infer(target.toString(), null) == MediaKind.HLS ->
                        if (ar) "اعرض الجودات" else "See qualities"
                    else -> if (ar) "تحميل" else "Download"
                })
            } },
            dismissButton = { TextButton(onClick = { shown = "" }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
}

@Composable
private fun BrowserFailure(ar: Boolean, failure: BrowserPageError, onRetry: () -> Unit, onHome: () -> Unit) {
    val (title, details) = when (failure) {
        BrowserPageError.LOAD_FAILED -> if (ar) "الصفحة ما اتفتحتش" to "اتأكد من الاتصال بالإنترنت أو جرّب رابط تاني."
            else "Couldn't open the page" to "Check your connection or try a different URL."
        BrowserPageError.WEBVIEW_UNAVAILABLE -> if (ar) "محرك المتصفح غير متاح" to "حدّث Android System WebView أو Chrome، وجرب تاني."
            else "Browser engine unavailable" to "Update Android System WebView or Chrome, then try again."
        BrowserPageError.RENDERER_STOPPED -> if (ar) "عرض الصفحة اتوقف" to "جرب تفتح الصفحة من جديد."
            else "Page rendering stopped" to "Try opening the page again."
    }
    BrowserPanel(Modifier.testTag("browser.error")) {
        Icon(Icons.Filled.ErrorOutline, null, Modifier.size(42.dp), tint = V2.Gold)
        Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text(details, color = V2.TextDim, textAlign = TextAlign.Center, fontSize = 13.sp)
        Button(onClick = onRetry) { Text(if (ar) "حاول تاني" else "Retry") }
        TextButton(onClick = onHome) { Text(if (ar) "صفحة البداية" else "Start page") }
    }
}

@Composable
private fun BrowserPanel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxSize().background(V2.Bg), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 390.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content)
    }
}

@Composable fun Chip(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.15f), contentColor = color) {
        Text(text, Modifier.padding(horizontal = 7.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
    }
}

internal data class CaptureSmartPlan(val video: YouTubeVideo?, val media: List<DetectedMedia>, val peerTube: PeerTubeVideo? = null)

/** Do not pick an arbitrary search result when several unrelated players were preloaded. */
internal fun captureSmartPlan(page: String, sources: List<DetectedMedia>, selected: DetectedMedia? = null): CaptureSmartPlan? {
    if (selected?.let { it.fromAd || it.drm.isProtected } == true) return null
    val media = sources.filterNot { it.fromAd }
    if (selected == null && media.none { it.drm.isProtected }) PeerTubeVideo.parse(page)?.let {
        return CaptureSmartPlan(null, emptyList(), peerTube = it)
    }
    val video = YouTubeVideo.forCapture(page, media, selected)
    val matches = if (video != null) media.filter { YouTubeVideo.fromMedia(it) == video }
        else {
            val groups = captureGroups(media)
            (if (selected == null) groups.singleOrNull() else groups.firstOrNull { group -> group.items.any { it.url == selected.url } })
                ?.items.orEmpty()
        }
    if (matches.any { it.drm.isProtected } || video == null && matches.none { it.isSmartCandidate() }) return null
    return CaptureSmartPlan(video, matches)
}
