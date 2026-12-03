package com.ahcrazy.video2.data

import androidx.compose.runtime.mutableStateMapOf
import com.ahcrazy.video2.core.util.SubtitleTrack
import com.ahcrazy.video2.core.util.SubtitleTracks

/**
 * The subtitle tracks the browser has seen, per page, and which of them the user wants saved with the video from that page.
 * The choice is read when a download of that page finishes. Held in memory only: it is about the page open right now.
 */
internal object SubtitleCatalog {
    private const val MAX_PAGES = 30
    private const val MAX_TRACKS = 80
    private val seen = mutableStateMapOf<String, List<SubtitleTrack>>()
    private val chosen = mutableStateMapOf<String, Set<String>>()

    fun key(page: String?): String = page.orEmpty().substringBefore('#')

    @Synchronized fun add(page: String?, track: SubtitleTrack) {
        val k = key(page)
        if (k.isEmpty()) return
        val old = seen[k].orEmpty()
        val at = old.indexOfFirst { it.url == track.url }
        val next = when {
            at >= 0 -> old.toMutableList().also { it[at] = track.copy(lang = track.lang.ifEmpty { old[at].lang }, label = track.label.ifEmpty { old[at].label }) }
            old.size >= MAX_TRACKS -> return
            else -> old + track
        }
        if (seen.size >= MAX_PAGES && k !in seen) seen.keys.firstOrNull()?.let { oldest -> seen.remove(oldest); chosen.remove(oldest) }
        seen[k] = next
    }

    fun tracks(page: String?): List<SubtitleTrack> = seen[key(page)].orEmpty()

    /** The user's choice, or the default (Arabic and English if offered) until they touch the list. */
    fun selected(page: String?): Set<String> {
        val k = key(page)
        return chosen[k] ?: SubtitleTracks.defaultSelection(seen[k].orEmpty())
    }

    @Synchronized fun toggle(page: String?, url: String) {
        val k = key(page)
        val now = selected(page)
        chosen[k] = if (url in now) now - url else now + url
    }

    @Synchronized fun toggleOn(page: String?, url: String) {
        val k = key(page)
        chosen[k] = selected(page) + url
    }

    fun selectedTracks(page: String?): List<SubtitleTrack> = tracks(page).filter { it.url in selected(page) }

    @Synchronized fun clear(page: String?) { key(page).let { seen.remove(it); chosen.remove(it) } }
}
