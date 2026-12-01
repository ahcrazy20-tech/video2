package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.media.YouTubeVideo
import com.ahcrazy.video2.core.media.httpMediaUrl
import com.ahcrazy.video2.core.model.MediaKind
import kotlinx.coroutines.flow.MutableStateFlow

/** Links that reach the app from outside: the Share menu, the clipboard banner, the widget and the quick tile. */
object IncomingLink {
    private val urlPattern = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val sitesWithVideos = setOf(
        "vimeo.com", "dailymotion.com", "facebook.com", "fb.watch", "tiktok.com", "twitter.com", "x.com",
        "instagram.com", "reddit.com", "twitch.tv", "archive.org", "ok.ru", "streamable.com", "bilibili.com",
    )

    /** The first web address inside shared text such as «شوف الفيديو ده https://youtu.be/…». */
    fun extract(text: CharSequence?): String? {
        val match = urlPattern.find(text?.take(8_192) ?: return null)?.value ?: return null
        val url = match.trimEnd('.', ',', ';', ')', ']', '!', '?', '،', '؛')
        return url.takeIf { httpMediaUrl(it) != null }
    }

    /** A page we can hand to the smart download (YouTube) or open in the capture browser. */
    fun looksLikeVideo(url: String): Boolean {
        val parsed = httpMediaUrl(url) ?: return false
        if (YouTubeVideo.parse(url) != null) return true
        val host = parsed.host.removePrefix("www.").removePrefix("m.")
        if (sitesWithVideos.any { host == it || host.endsWith(".$it") }) return true
        return MediaKind.infer(url, null).let { it.isCompleteVideo && it != MediaKind.OTHER }
    }

    /** True for links the smart download can take directly; everything else is opened in the browser to capture. */
    fun isSmartDownloadable(url: String): Boolean = YouTubeVideo.parse(url) != null

    /** A link waiting to be handled by the root screen. */
    val pending = MutableStateFlow<String?>(null)
    /** Set by the widget and quick tile: «الصق من الحافظة وابدأ». The root screen clears it once it has read the clipboard. */
    val pasteWanted = MutableStateFlow(false)

    fun offer(url: String) { pending.value = url }
    fun requestPaste() { pasteWanted.value = true }
}
