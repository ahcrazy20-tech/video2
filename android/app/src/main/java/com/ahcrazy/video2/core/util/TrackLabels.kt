package com.ahcrazy.video2.core.util

import java.util.Locale

/** Names for the audio and subtitle tracks inside a video file, as the track picker shows them. */
object TrackLabels {
    /** 6 channels are "5.1", 8 are "7.1"; null when the file does not say. */
    fun channelText(count: Int): String? = when {
        count <= 0 -> null
        count == 1 -> "1.0"
        count == 2 -> "2.0"
        count == 6 -> "5.1"
        count == 8 -> "7.1"
        else -> "${count}ch"
    }

    /** The language's own name for a container code ("eng", "en-US", "ara"), or null when the code is unknown. */
    fun language(code: String?, ar: Boolean): String? {
        val two = LangCodes.twoLetter(code)
        if (two.isEmpty()) return null
        SubtitleTracks.languageName(two, ar)?.let { return it }
        val shown = Locale.forLanguageTag(two).getDisplayLanguage(Locale.forLanguageTag(if (ar) "ar" else "en"))
        return shown.takeIf { it.isNotBlank() && !it.equals(two, ignoreCase = true) }
    }

    /** "English · 5.1", "Arabic · Commentary · 2.0"; "Track 2" when the file says nothing. [position] counts from 1. */
    fun label(code: String?, name: String?, channels: Int, ar: Boolean, position: Int): String {
        val parts = mutableListOf<String>()
        language(code, ar)?.let(parts::add)
        name?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 && parts.none { p -> p.equals(it, ignoreCase = true) } }?.let(parts::add)
        channelText(channels)?.let(parts::add)
        return parts.joinToString(" · ").ifEmpty { if (ar) "مسار $position" else "Track $position" }
    }
}
