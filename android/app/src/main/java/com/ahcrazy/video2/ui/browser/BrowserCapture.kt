package com.ahcrazy.video2.ui.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.ahcrazy.video2.core.media.BrowserAdMode
import com.ahcrazy.video2.core.media.BrowserAdRules
import com.ahcrazy.video2.core.media.DesktopSite
import com.ahcrazy.video2.core.media.FindInPage
import com.ahcrazy.video2.core.media.httpMediaUrl
import com.ahcrazy.video2.core.media.MediaRequestContexts
import com.ahcrazy.video2.core.media.ObservedMediaRequest
import com.ahcrazy.video2.core.media.pageReferer
import com.ahcrazy.video2.core.media.safeHeader
import com.ahcrazy.video2.core.media.YouTubeVideo
import com.ahcrazy.video2.core.media.isMediaFragment
import com.ahcrazy.video2.core.media.isPlayerTrackDelivery
import com.ahcrazy.video2.core.util.SubtitleTracks
import com.ahcrazy.video2.data.SubtitleCatalog
import com.ahcrazy.video2.core.media.isVideoAd
import com.ahcrazy.video2.core.media.origin
import com.ahcrazy.video2.core.model.DRMKind
import com.ahcrazy.video2.core.model.DetectedMedia
import com.ahcrazy.video2.core.model.DownloadAuth
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.MediaProblem
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

internal class BrowserSession(saved: BrowserPages? = null) {
    val tabs = mutableStateListOf<BrowserTab>().apply {
        saved?.tabs?.forEach { page -> add(BrowserTab(page.id, page.url).apply { adBlockPaused = page.shieldPaused }) }
        if (isEmpty()) add(BrowserTab())
    }
    var currentId by mutableStateOf(saved?.selectedId?.takeIf { id -> tabs.any { it.id == id } } ?: tabs.first().id)
    val current: BrowserTab get() = tabs.first { it.id == currentId }

    /** Keep the selected tab even when more tabs are open than the bounded disk snapshot allows. */
    fun pages(): BrowserPages {
        val selected = current
        val keep = tabs.filter { it !== selected }.takeLast(SAVED_BROWSER_TABS - 1).toSet() + selected
        return BrowserPages(selected.id, tabs.filter { it in keep }.map { BrowserPage(it.id, it.restorablePage, it.adBlockPaused) })
    }

    fun add() { BrowserTab().also { tabs.add(it); currentId = it.id } }

    /** Keep the actual watch page and its session when returning from an unavailable download. */
    fun reopenSource(page: String): BrowserTab? {
        val target = httpMediaUrl(page) ?: return null
        val retained = current.takeIf { httpMediaUrl(it.url) == target } ?: tabs.firstOrNull { httpMediaUrl(it.url) == target }
        if (retained != null) { currentId = retained.id; return retained }
        // "Open source" is explicit navigation, but shouldn't sacrifice the user's unrelated page.
        val destination = current.takeIf { it.url.isBlank() } ?: BrowserTab()
        if (!destination.open(target.toString())) return null
        if (destination !in tabs) tabs.add(destination)
        currentId = destination.id
        return destination
    }
    fun close(tab: BrowserTab) {
        tabs.remove(tab)
        if (tabs.isEmpty()) add() else if (currentId == tab.id) currentId = tabs.first().id
        tab.destroy()
    }
    fun destroy() { tabs.forEach { it.destroy() } }
}

internal enum class BrowserPageError { LOAD_FAILED, WEBVIEW_UNAVAILABLE, RENDERER_STOPPED }
internal enum class PlaybackHint { PLAYER, IN_PAGE, SEGMENTED }
internal data class WebFullscreen(val view: View, val callback: WebChromeClient.CustomViewCallback)

/** The WebView and all callbacks belong to this tab, independent of Compose selecting another tab. */
internal class BrowserTab(val id: String = UUID.randomUUID().toString(), restoredPage: String = "") {
    var title by mutableStateOf(httpMediaUrl(restoredPage)?.host ?: "تبويب جديد")
    var url by mutableStateOf(restoredPage)
        private set
    var restorablePage by mutableStateOf(savedBrowserPage(restoredPage))
        private set
    var address by mutableStateOf(restoredPage)
    var progress by mutableStateOf(0f)
    var loading by mutableStateOf(false)
    val detected = mutableStateListOf<DetectedMedia>()
    var drm by mutableStateOf(DRMKind.NONE)
        private set
    var playbackHint by mutableStateOf<PlaybackHint?>(null)
        private set
    var captureRevision by mutableStateOf(0)
        private set
    var fullscreen by mutableStateOf<WebFullscreen?>(null)
        private set
    var failure by mutableStateOf<BrowserPageError?>(null)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    var canGoForward by mutableStateOf(false)
        private set
    var adBlockPaused by mutableStateOf(false)
    /** "Desktop site" for this tab only: desktop user agent, wide layout and a reload (downloads use the same agent). */
    var desktopSite by mutableStateOf(false)
        private set
    var findOpen by mutableStateOf(false)
        private set
    var findQuery by mutableStateOf("")
        private set
    var findActive by mutableStateOf(0)
        private set
    var findTotal by mutableStateOf(0)
        private set
    private var phoneAgent: String? = null
    private var phoneWideViewport = false
    private var phoneOverview = false
    private var desktopHandle: ScriptHandler? = null
    var savedAdMode = BrowserAdMode.BALANCED
        private set
    @Volatile private var activeAdMode = BrowserAdMode.BALANCED
    private var cosmeticHandle: ScriptHandler? = null
    @Volatile private var webView: WebView? = null
    private val main = Handler(Looper.getMainLooper())
    private val framesWithDrm = mutableSetOf<String>()
    private val urlsWithDrm = mutableMapOf<String, DRMKind>()
    private val requestContexts = MediaRequestContexts()
    private val downloadUserAgents = mutableMapOf<HttpUrl, String>()
    @Volatile private var pageEpoch = 0
    @Volatile private var lastTrackSignalEpoch = -1
    private var destroyed = false

    fun open(raw: String): Boolean {
        val target = browserTarget(raw) ?: return false
        startPage(target)
        webView?.loadUrl(target)
        return true
    }

    fun goBack() { webView?.takeIf { it.canGoBack() }?.goBack() }

    fun goForward() { webView?.takeIf { it.canGoForward() }?.goForward() }

    fun reload() {
        if (url.isBlank()) return
        if (failure != null || webView == null) open(url) else webView?.reload()
    }

    fun goHome() {
        startPage("")
        loading = false
        title = "تبويب جديد"
        disposeWebView()
    }

    fun toggleDesktopSite() {
        desktopSite = !desktopSite
        val view = webView ?: return // a tab that is not mounted yet picks the choice up when its view is made
        applyViewMode(view)
        reload()
    }

    private fun applyViewMode(view: WebView) {
        val settings = view.settings
        settings.userAgentString = if (desktopSite) DesktopSite.userAgent(phoneAgent) else phoneAgent
        settings.useWideViewPort = desktopSite || phoneWideViewport
        settings.loadWithOverviewMode = desktopSite || phoneOverview
        // Pinch zoom matters on a 1024 px wide page; the phone layout keeps WebView's own defaults.
        settings.builtInZoomControls = desktopSite
        settings.displayZoomControls = false
        desktopHandle?.let { runCatching { it.remove() } }
        desktopHandle = null
        if (desktopSite && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            desktopHandle = runCatching { WebViewCompat.addDocumentStartJavaScript(view, DesktopSite.VIEWPORT_SCRIPT, setOf("*")) }.getOrNull()
        }
    }

    fun openFind() { findOpen = true }

    fun find(query: String) {
        findQuery = FindInPage.clean(query)
        val view = webView ?: return
        if (FindInPage.shouldSearch(findQuery)) view.findAllAsync(findQuery) else {
            view.clearMatches()
            findActive = 0
            findTotal = 0
        }
    }

    fun findStep(forward: Boolean) { if (findTotal > 0) webView?.findNext(forward) }

    fun closeFind() {
        findOpen = false
        findQuery = ""
        findActive = 0
        findTotal = 0
        webView?.clearMatches()
    }

    fun auth(media: DetectedMedia? = null, targetUrl: String? = media?.url): DownloadAuth {
        val target = httpMediaUrl(targetUrl)
        val ua = target?.let(downloadUserAgents::get) ?: webView?.settings?.userAgentString ?: DownloadAuth.CHROME_UA
        if (target != null) requestContexts.get(target)?.let { return it.authFor(target, ua) }
        return DownloadAuth(ua, referer = pageReferer(httpMediaUrl(media?.requestReferer ?: url), target), useBrowserCookies = true)
    }

    fun noteDownloadFailure(target: String, problem: MediaProblem?, status: Int?) {
        if (problem?.needsNewLink != true) return
        val i = detected.indexOfFirst { it.url == target }
        if (i >= 0) detected[i] = detected[i].copy(probed = true, probeProblem = problem, checkedAtMs = null, probeHttpStatus = status, probeRetryAtMs = null, probeHost = null)
    }

    fun rescan() { webView?.evaluateJavascript("window.__v2Scan && window.__v2Scan()", null) }

    fun exitFullscreen() {
        val active = fullscreen ?: return
        fullscreen = null
        (active.view.parent as? ViewGroup)?.removeView(active.view)
        active.callback.onCustomViewHidden()
    }

    private fun notePlayback(hint: PlaybackHint) {
        if (hint.ordinal > (playbackHint?.ordinal ?: -1)) playbackHint = hint
    }

    fun ingest(incoming: DetectedMedia) {
        if (destroyed || incoming.isFragment) return
        val oldIndex = detected.indexOfFirst { it.url == incoming.url }
        val old = detected.getOrNull(oldIndex)
        val protection = old?.drm?.takeIf { it.isProtected } ?: urlsWithDrm[incoming.url] ?: incoming.drm.takeIf { it.isProtected }
            ?: if (incoming.requestReferer?.let { it in framesWithDrm } == true) DRMKind.UNKNOWN_PROTECTED else DRMKind.NONE
        if (protection.isProtected) {
            drm = protection
            if (urlsWithDrm.size < 200) urlsWithDrm[incoming.url] = protection
        }
        val next = if (old == null) incoming.copy(drm = protection) else old.copy(
            title = incoming.title.takeIf { incoming.extractionMethod.startsWith("player-") ||
                (incoming.extractionMethod.startsWith("html5") && !old.extractionMethod.startsWith("player-") && !old.extractionMethod.startsWith("html5")) } ?: old.title,
            kind = mergedKind(old, incoming),
            mime = incoming.mime ?: old.mime, drm = protection,
            extractionMethod = when {
                incoming.extractionMethod == "webview-download" -> incoming.extractionMethod
                old.extractionMethod == "webview-download" -> old.extractionMethod
                incoming.extractionMethod.startsWith("html5") || incoming.extractionMethod.startsWith("player-") -> incoming.extractionMethod
                else -> old.extractionMethod
            },
            qualityLabel = incoming.qualityLabel ?: old.qualityLabel,
            durationSec = incoming.durationSec ?: old.durationSec, width = incoming.width ?: old.width, height = incoming.height ?: old.height,
            byteSize = incoming.byteSize ?: old.byteSize, variants = incoming.variants.ifEmpty { old.variants }, probed = old.probed || incoming.probed,
            requestReferer = incoming.requestReferer?.takeIf { old.requestReferer == null || (incoming.extractionMethod == "webview-request") } ?: old.requestReferer,
            fromAd = old.fromAd || incoming.fromAd,
            probeProblem = if (incoming.probed) incoming.probeProblem else old.probeProblem,
            checkedAtMs = if (incoming.probed) incoming.checkedAtMs else old.checkedAtMs,
            probeHttpStatus = if (incoming.probed) incoming.probeHttpStatus else old.probeHttpStatus,
            probeRetryAtMs = if (incoming.probed) incoming.probeRetryAtMs else old.probeRetryAtMs,
            probeHost = if (incoming.probed) incoming.probeHost else old.probeHost,
            checkedVariantUrl = if (incoming.probed) incoming.checkedVariantUrl else old.checkedVariantUrl,
            checkedAudioGroup = if (incoming.probed) incoming.checkedAudioGroup else old.checkedAudioGroup,
            publicPageUrl = incoming.publicPageUrl ?: old.publicPageUrl
        )
        if (old == next) return
        if (oldIndex >= 0) detected[oldIndex] = next else {
            if (detected.size >= 150) {
                val lowest = detected.indices.minByOrNull { mediaScore(detected[it]) } ?: return
                if (mediaScore(detected[lowest]) >= mediaScore(next)) return
                detected.removeAt(lowest)
            }
            detected.add(next)
        }
    }

    private fun resetCapture() {
        pageEpoch++
        captureRevision = pageEpoch
        detected.clear()
        drm = DRMKind.NONE
        playbackHint = null
        framesWithDrm.clear()
        urlsWithDrm.clear()
        requestContexts.reset(pageEpoch)
        downloadUserAgents.clear()
    }

    private fun startPage(target: String) {
        exitFullscreen()
        resetCapture()
        findOpen = false
        findQuery = ""
        findActive = 0
        findTotal = 0
        url = target
        address = target
        if (target.isEmpty()) restorablePage = "" else rememberPage(target)
        failure = null
        loading = true
        progress = 0f
    }

    private fun updateRoute(target: String) {
        if (httpMediaUrl(target) == httpMediaUrl(url)) return
        val wasEditing = address != url
        resetCapture()
        url = target
        rememberPage(target)
        if (!wasEditing) address = target
    }

    private fun rememberPage(target: String) {
        // A transient media URL or a login redirect must not replace the last restorable page.
        savedBrowserPage(target).takeIf(String::isNotEmpty)?.let { restorablePage = it }
    }

    /** Attach the retained WebView inside a clipped native container for this viewport only. */
    fun mount(container: FrameLayout, script: String, rules: BrowserAdRules, cosmetics: String, mode: BrowserAdMode?) {
        if (destroyed || url.isBlank() || failure == BrowserPageError.WEBVIEW_UNAVAILABLE || failure == BrowserPageError.RENDERER_STOPPED) return
        val previous = webView
        try {
            if (mode != null) savedAdMode = mode
            val effective = if (adBlockPaused) BrowserAdMode.OFF else savedAdMode
            val changed = effective != activeAdMode
            val view = previous ?: createWebView(container.context, script, rules, cosmetics)
            if (previous == null || changed) configureAdBlock(view, effective, cosmetics)
            if (view.parent !== container) {
                (view.parent as? ViewGroup)?.removeView(view)
                container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                view.onResume()
            }
            if (previous == null) view.loadUrl(url)
            else if (changed) reload() // Replace any CSS and already-loaded requests from the old policy.
        } catch (_: RuntimeException) {
            disposeWebView()
            loading = false
            failure = BrowserPageError.WEBVIEW_UNAVAILABLE
        }
    }

    fun unmount(container: FrameLayout) {
        webView?.takeIf { it.parent === container }?.let { view ->
            exitFullscreen()
            view.onPause()
            container.removeView(view)
        }
    }

    private fun configureAdBlock(view: WebView, mode: BrowserAdMode, cosmetics: String) {
        activeAdMode = mode
        val strict = mode == BrowserAdMode.STRICT
        // In single-window mode a target=_blank link can become a same-window navigation.
        // Strict mode puts new windows through onCreateWindow and denies them instead.
        view.settings.setSupportMultipleWindows(strict)
        cosmeticHandle?.let { runCatching { it.remove() } }
        cosmeticHandle = if (strict) runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(view, cosmetics, setOf("*")) else null
        }.getOrNull() else null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(context: Context, script: String, rules: BrowserAdRules, cosmetics: String): WebView {
        val view = WebView(context)
        webView = view
        view.setBackgroundColor(Color.WHITE)
        phoneAgent = view.settings.userAgentString
        phoneWideViewport = view.settings.useWideViewPort
        phoneOverview = view.settings.loadWithOverviewMode
        view.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            allowFileAccess = false
            allowContentAccess = false
        }
        if (desktopSite) applyViewMode(view)
        view.setFindListener { active, total, _ ->
            if (view === webView) {
                findActive = active
                findTotal = total
            }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        val bridge = runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) false else {
                // Only bounded observation data; no download or privileged native commands.
                WebViewCompat.addWebMessageListener(view, "Video2Media", setOf("*")) { _, message, sourceOrigin, isMainFrame, _ ->
                    if (view !== webView) return@addWebMessageListener
                    val origin = httpMediaUrl(sourceOrigin.toString()) ?: return@addWebMessageListener
                    if (isMainFrame && httpMediaUrl(view.url)?.origin() != origin.origin()) return@addWebMessageListener
                    message.data?.let { ingestMessage(it, origin, rules, if (isMainFrame) httpMediaUrl(view.url) else null) }
                }
                true
            }
        }.getOrDefault(false)
        val early = runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) false else {
                WebViewCompat.addDocumentStartJavaScript(view, script, setOf("*"))
                true
            }
        }.getOrDefault(false)
        view.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean = false

            override fun onProgressChanged(v: WebView?, newProgress: Int) { if (v === webView) progress = newProgress / 100f }
            override fun onShowCustomView(custom: View, callback: CustomViewCallback) {
                if (view !== webView || !view.isAttachedToWindow || fullscreen != null) callback.onCustomViewHidden()
                else fullscreen = WebFullscreen(custom, callback)
            }

            override fun onHideCustomView() { if (view === webView) exitFullscreen() }

            override fun onReceivedTitle(v: WebView?, newTitle: String?) {
                if (v === webView && !newTitle.isNullOrBlank()) title = newTitle
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = httpMediaUrl(request.url.toString()) ?: return request.isForMainFrame
                return rules.blocksNavigation(target, activeAdMode)
            }

            override fun onPageStarted(view: WebView, target: String?, favicon: Bitmap?) {
                if (view !== webView || httpMediaUrl(target) == null) return
                startPage(target.orEmpty())
                updateHistory(view)
            }

            override fun onPageFinished(view: WebView, target: String?) {
                if (view !== webView || target != view.url) return
                loading = false
                updateHistory(view)
                if (failure == null && httpMediaUrl(target) != null) {
                    if (activeAdMode == BrowserAdMode.STRICT && cosmeticHandle == null) view.evaluateJavascript(cosmetics, null)
                    if (desktopSite && desktopHandle == null) view.evaluateJavascript(DesktopSite.VIEWPORT_SCRIPT, null)
                    if (!early) view.evaluateJavascript(script, null)
                    else rescan()
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, target: String?, isReload: Boolean) {
                if (view !== webView) return
                updateHistory(view)
                if (target != null && httpMediaUrl(target) != null && httpMediaUrl(target) != httpMediaUrl(url)) {
                    updateRoute(target)
                    if (!loading) main.postDelayed({ if (view === webView && url == target) rescan() }, 250)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (view === webView && request.isForMainFrame) {
                    loading = false
                    failure = BrowserPageError.LOAD_FAILED
                    updateHistory(view)
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === webView) {
                    disposeWebView(rendererStopped = true)
                    loading = false
                    failure = BrowserPageError.RENDERER_STOPPED
                }
                return true // This WebView cannot be reused. Retry creates a new renderer without losing the UI.
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (view !== webView) return null
                val target = httpMediaUrl(request.url.toString()) ?: return null
                if (rules.blocksRequest(target, request.isForMainFrame, activeAdMode)) {
                    return WebResourceResponse("text/plain", "UTF-8", 204, "No Content",
                        mapOf("Cache-Control" to "no-store"), byteArrayOf().inputStream())
                }
                val adSource = rules.isAdSource(target)
                if (request.method != "GET") return null
                val epoch = pageEpoch
                // A WebVTT/SRT file requested by the page is a subtitle track: remember it, never treat it as media.
                SubtitleTracks.fromReport(target.toString(), null, null)?.takeIf { it.format != "hls" }?.let { sub ->
                    main.post { if (view === webView && epoch == pageEpoch) SubtitleCatalog.add(url, sub) }
                    return null
                }
                val track = target.isPlayerTrackDelivery()
                if (target.isMediaFragment()) {
                    if (track && !adSource && lastTrackSignalEpoch != epoch) {
                        lastTrackSignalEpoch = epoch
                        main.post { if (view === webView && epoch == pageEpoch) notePlayback(PlaybackHint.SEGMENTED) }
                    }
                    return null
                }
                val header = request.requestHeaders
                val accept = header.header("Accept")?.substringBefore(',')?.takeIf { it.startsWith("video/") || it.startsWith("audio/") }
                val kind = MediaKind.infer(target.toString(), accept)
                // Extensionless assets can be identified by the JS response MIME *after* this callback.
                // Don't fill the bounded map with static page furniture.
                if (!track && kind == MediaKind.OTHER && target.pathSegments.last().substringAfterLast('.', "").lowercase() in STATIC_EXTENSIONS) return null
                val observed = ObservedMediaRequest.from(header)
                if (requestContexts.remember(epoch, target, observed) && (track || (kind != MediaKind.OTHER && kind != MediaKind.TS))) main.post {
                    if (view === webView && epoch == pageEpoch) {
                        if (track && detected.none { it.url == target.toString() }) {
                            if (!adSource) notePlayback(PlaybackHint.SEGMENTED)
                        } else candidate(target, kind, accept, "webview-request", httpMediaUrl(observed.referer), ad = adSource)
                    }
                }
                return null // Do not proxy or execute a second request.
            }
        }
        view.setDownloadListener { target, ua, disposition, mime, length ->
            if (view !== webView) return@setDownloadListener
            val remote = httpMediaUrl(target) ?: return@setDownloadListener
            val filename = disposition?.let { android.webkit.URLUtil.guessFileName(target, it, mime) }
            val kind = MediaKind.infer(target, mime).takeIf { it != MediaKind.OTHER } ?: MediaKind.infer(filename.orEmpty(), mime)
            if (kind == MediaKind.OTHER || kind == MediaKind.TS) return@setDownloadListener
            // An attachment can start a navigation without ever replacing the displayed document.
            // Keep that document as the page (and referer); do not reload it to recover the URL bar.
            val visiblePage = view.url
            val referer = httpMediaUrl(visiblePage)
            if (visiblePage != null && referer != null && referer != remote && httpMediaUrl(url) == remote) {
                updateRoute(visiblePage)
                loading = false
                failure = null
                updateHistory(view)
            }
            if (downloadUserAgents.size < 50) ua.safeHeader(512)?.let { downloadUserAgents[remote] = it }
            candidate(remote, kind, mime, "webview-download", referer, ad = rules.isAdSource(remote),
                label = filename, size = length.takeIf { it > 0 })
        }
        if (!bridge) main.postDelayed(object : Runnable {
            override fun run() {
                if (view !== webView) return
                val origin = httpMediaUrl(view.url)
                if (view.isAttachedToWindow && origin != null) {
                    val epoch = pageEpoch
                    view.evaluateJavascript("window.__v2Drain ? window.__v2Drain() : []") { result ->
                        if (view === webView && epoch == pageEpoch && result.length <= 600_000) runCatching {
                            val arr = JSONArray(result)
                            if (origin == httpMediaUrl(url)) {
                                for (i in 0 until minOf(80, arr.length())) ingestMessage(arr.optString(i), origin, rules)
                            }
                        }
                    }
                }
                main.postDelayed(this, 1600)
            }
        }, 1600)
        return view
    }

    private fun ingestMessage(payload: String, origin: HttpUrl, rules: BrowserAdRules, livePage: HttpUrl? = null) {
        if (destroyed || payload.length !in 1..24_000) return
        val body = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val frame = httpMediaUrl(body.optString("page"))?.takeIf { it.origin() == origin.origin() } ?: return
        val current = httpMediaUrl(url) ?: return
        if (livePage != null && (frame != livePage || frame != current)) return
        if (body.optString("type") == "playback") {
            val hint = when (body.optString("mode")) {
                "player" -> PlaybackHint.PLAYER
                "in-page" -> PlaybackHint.IN_PAGE
                "segmented" -> PlaybackHint.SEGMENTED
                else -> return
            }
            notePlayback(hint)
            return
        }
        if (body.optString("type") == "subtitle") {
            val item = body.optJSONObject("item") ?: return
            val link = httpMediaUrl(item.optString("url")) ?: return
            SubtitleTracks.fromReport(link.toString(), item.optString("lang"), item.optString("label"))
                ?.let { SubtitleCatalog.add(current.toString(), it) }
            return
        }
        if (body.optString("type") == "drm") {
            val media = httpMediaUrl(body.optString("url"))?.toString()
            drm = DRMKind.UNKNOWN_PROTECTED
            if (media != null && urlsWithDrm.size < 200) urlsWithDrm[media] = drm
            if (media == null && framesWithDrm.size < 40) framesWithDrm.add(frame.toString())
            for (i in detected.indices) {
                val item = detected[i]
                if (!item.drm.isProtected && (item.url == media || (media == null && item.requestReferer == frame.toString()))) {
                    detected[i] = item.copy(drm = drm)
                }
            }
            return
        }
        if (body.optString("type") != "media") return
        val item = body.optJSONObject("item") ?: return
        val target = httpMediaUrl(item.optString("url")) ?: return
        val type = item.optString("mime").take(150).takeIf { it.isNotBlank() }
        val method = item.optString("method", "page").takeIf { it.matches(Regex("[a-z0-9-]{1,32}")) } ?: "page"
        if (target.isPlayerTrackDelivery() && (!item.optBoolean("completeTrack") ||
                !(method.startsWith("player-") || method.startsWith("html5")))) return
        val kind = MediaKind.infer(target.toString(), type)
        if (kind == MediaKind.TS) return
        val protection = runCatching { DRMKind.valueOf(item.optString("drm")) }.getOrDefault(DRMKind.NONE)
        ingest(DetectedMedia(
            url = target.toString(), title = item.optString("name").take(512).ifBlank { body.optString("title").take(512).ifBlank { titleFor(target) } },
            kind = kind, mime = type, qualityLabel = item.optString("label").take(40).ifBlank { null },
            drm = protection, pageUrl = current.toString(), extractionMethod = method,
            durationSec = item.optDouble("duration").takeIf { it.isFinite() && it > 0 },
            width = item.optInt("width").takeIf { it in 1..16384 }, height = item.optInt("height").takeIf { it in 1..16384 },
            requestReferer = frame.toString(), publicPageUrl = YouTubeVideo.parse(frame.toString())?.watchUrl, fromAd = item.optBoolean("ad") || target.isVideoAd() || rules.isAdSource(target)
        ))
    }

    private fun candidate(target: HttpUrl, kind: MediaKind, mime: String?, method: String, ref: HttpUrl?, ad: Boolean = false, label: String? = null, size: Long? = null) {
        if (httpMediaUrl(url) == null) return
        ingest(DetectedMedia(target.toString(), label?.take(250)?.ifBlank { titleFor(target) } ?: titleFor(target), kind,
            mime = mime, pageUrl = url, extractionMethod = method, byteSize = size,
            requestReferer = ref?.toString(), publicPageUrl = YouTubeVideo.parse(ref?.toString())?.watchUrl,
            fromAd = ad || target.isVideoAd()))
    }

    private fun titleFor(url: HttpUrl) = title.takeUnless { it == "تبويب جديد" || it.isBlank() }
        ?: url.pathSegments.last().ifBlank { url.host }

    private fun updateHistory(view: WebView) {
        canGoBack = view.canGoBack()
        canGoForward = view.canGoForward()
    }

    private fun disposeWebView(rendererStopped: Boolean = false) {
        val view = webView
        webView = null
        cosmeticHandle = null
        desktopHandle = null
        exitFullscreen()
        main.removeCallbacksAndMessages(null)
        canGoBack = false
        canGoForward = false
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
            if (!rendererStopped) view.stopLoading()
            view.destroy()
        }
    }

    fun destroy() {
        destroyed = true
        disposeWebView()
    }

    private fun Map<String, String>.header(name: String) = entries.firstOrNull { it.key.equals(name, true) }?.value
}

/** Explicit URLs are validated; a search term or bare host becomes a safe HTTP(S) target. */
internal fun browserTarget(raw: String): String? {
    val text = raw.trim().takeIf { it.isNotEmpty() && it.length <= 16_384 } ?: return null
    httpMediaUrl(text)?.let { return it.toString() }
    if (text.contains("://")) return null
    if (text.contains('.') && text.none(Char::isWhitespace)) return httpMediaUrl("https://$text")?.toString()
    return httpMediaUrl("https://www.google.com/search?q=${URLEncoder.encode(text, "UTF-8")}")?.toString()
}

internal fun mediaScore(item: DetectedMedia): Int =
    (if (item.canDownload) 100 else 0) + (if (item.kind.isCompleteVideo) 50 else 0) + (if (item.canPlay) 15 else 0) +
        (if (item.probed && item.probeProblem == null) 25 else 0) + (if (item.probeProblem != null) -100 else 0) +
        (if ((item.durationSec ?: 0.0) > 5.0) 18 else 0) + (if (item.extractionMethod.startsWith("html5")) 22 else 0) +
        minOf((item.height ?: 0) / 32, 40) + (if (item.drm.isProtected) -100 else 0) + (if (item.fromAd) -100 else 0)

internal data class BrowserStream(val media: DetectedMedia, val auth: DownloadAuth)

private val STATIC_EXTENSIONS = setOf("css", "js", "mjs", "svg", "png", "jpg", "jpeg", "webp", "gif", "ico", "woff", "woff2", "ttf", "html")

// Computing a score parses the URL, so calculate it once per source, not per comparison.
internal fun rankSources(items: List<DetectedMedia>): List<DetectedMedia> =
    items.map { it to mediaScore(it) }.sortedByDescending { it.second }.map { it.first }

internal fun verificationQueue(items: List<DetectedMedia>, now: Long = System.currentTimeMillis()): List<String> =
    items.filterNot { it.drm.isProtected || it.probeProblem?.needsNewLink == true ||
        (it.probeRetryAtMs ?: 0L) > now }
        .sortedBy { when {
            it.downloadChecked(now) -> 2
            it.probed -> 1
            else -> 0
        } }.take(6).map { it.url }

internal fun mergedKind(old: DetectedMedia, incoming: DetectedMedia): MediaKind = when {
    incoming.kind == MediaKind.OTHER -> old.kind
    incoming.probed && incoming.probeProblem == null -> incoming.kind
    old.probed && old.probeProblem == null && old.kind != MediaKind.OTHER -> old.kind
    incoming.mime != null || old.kind == MediaKind.OTHER -> incoming.kind
    else -> old.kind
}
