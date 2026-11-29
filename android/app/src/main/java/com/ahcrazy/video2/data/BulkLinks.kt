package com.ahcrazy.video2.data

import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.media.YouTubeVideo
import com.ahcrazy.video2.core.media.httpMediaUrl
import com.ahcrazy.video2.core.model.MediaKind
import kotlinx.coroutines.flow.first
import java.io.IOException

/** What happened to a pasted list of links. */
internal data class BulkOutcome(
    val queued: Int, val duplicates: Int, val failed: List<String>, val serversOff: Boolean,
)

private val urlPattern = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

/** Every web address in [text], in order, without repeats (at most [limit]). */
internal fun linksIn(text: String, limit: Int = 30): List<String> {
    val seen = LinkedHashSet<String>()
    urlPattern.findAll(text).forEach { match ->
        val url = match.value.trimEnd('.', ',', ';', ')', ']', '!', '?', '،', '؛')
        if (httpMediaUrl(url) != null) seen += url
    }
    return seen.take(limit)
}

/**
 * Adds many links to the download queue one after another. YouTube links use the smart download (only if the
 * user allowed the public servers); direct video files are queued as they are; any other page must be opened
 * in the browser so the capture can find the video.
 */
internal suspend fun queueLinks(app: Video2Application, text: String, maxHeight: Int, plan: JobPlan): BulkOutcome {
    val downloads = app.downloads
    val height = maxHeight.takeIf { it > 0 }
    val serversOn = app.settings.smartServersAllowed.first()
    var queued = 0
    var duplicates = 0
    var serversOff = false
    val failed = mutableListOf<String>()
    for (url in linksIn(text)) {
        val video = YouTubeVideo.parse(url)
        if (video != null) {
            if (!serversOn) { serversOff = true; failed += url; continue }
            val request = SmartDownloadRequest(video, null)
            if (downloads.activeSmartJob(request) != null) { duplicates++; continue }
            val result = try {
                app.smartDownloads.find(request, maxHeight, permitServers = { true })
            } catch (_: IOException) { null }
            if (result is SmartResult.Ready) {
                synchronized(downloads) { downloads.rules.withPlan(plan) { downloads.enqueueSmart(result.candidate, request, height) } }
                queued++
            } else failed += url
        } else if (MediaKind.infer(url, null).isCompleteVideo) {
            synchronized(downloads) { downloads.rules.withPlan(plan) { downloads.enqueueManual(url, "", null, maxHeight = height) } }
            queued++
        } else failed += url
    }
    return BulkOutcome(queued, duplicates, failed, serversOff)
}
