package com.ahcrazy.video2.data.follow

import java.net.URI
import java.net.URLDecoder

/** Pure helpers that find episode links in a show's page or feed. */
internal object EpisodeLinks {
    private val href = Regex("""<a\s[^>]*?href\s*=\s*["']([^"'#][^"']*)["']""", RegexOption.IGNORE_CASE)
    private val entry = Regex("""<(entry|item)\b.*?</\1>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val atomLink = Regex("""<link[^>]*?href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val rssLink = Regex("""<link>\s*(?:<!\[CDATA\[)?(https?://[^<\]\s]+)""", RegexOption.IGNORE_CASE)
    private val episode = Regex("""episode|/ep[-_/]?\d|[-_/]e\d{1,4}\b|الحلق|حلقة|حلقه|\d{1,4}""", RegexOption.IGNORE_CASE)

    fun isFeed(text: String): Boolean = text.take(600).let { "<rss" in it || "<feed" in it }

    /** Item links of an RSS or Atom feed. */
    fun feedLinks(xml: String): List<String> = entry.findAll(xml).mapNotNull { m ->
        (atomLink.find(m.value)?.groupValues?.get(1) ?: rssLink.find(m.value)?.groupValues?.get(1))?.replace("&amp;", "&")
    }.distinct().toList()

    /** Links of a web page on the same site whose address looks like an episode (has a number or says "episode"). */
    fun pageLinks(html: String, pageUrl: String): List<String> {
        val base = runCatching { URI(pageUrl) }.getOrNull() ?: return emptyList()
        return href.findAll(html).mapNotNull { m ->
            val raw = m.groupValues[1].replace("&amp;", "&").trim()
            val full = runCatching { base.resolve(raw.replace(" ", "%20")) }.getOrNull() ?: return@mapNotNull null
            if (full.scheme?.startsWith("http") != true || full.host != base.host) return@mapNotNull null
            val url = full.toString().substringBefore('#')
            val path = url.substringAfter(full.host.orEmpty())
            val readable = runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
            url.takeIf { url != pageUrl && episode.containsMatchIn(readable) }
        }.distinct().toList()
    }

    /** The feed address of a YouTube playlist or channel link, or null when it must be read from the page first. */
    fun youtubeFeed(url: String): String? {
        if ("youtube.com" !in url && "youtu.be" !in url) return null
        val base = "https://www.youtube.com/feeds/videos.xml?"
        Regex("""[?&]list=([\w-]+)""").find(url)?.let { return base + "playlist_id=" + it.groupValues[1] }
        Regex("""/channel/(UC[\w-]{22})""").find(url)?.let { return base + "channel_id=" + it.groupValues[1] }
        return null
    }

    fun youtubeChannelId(html: String): String? =
        Regex(""""(?:channelId|externalId)":"(UC[\w-]{22})"""").find(html)?.groupValues?.get(1)
}
