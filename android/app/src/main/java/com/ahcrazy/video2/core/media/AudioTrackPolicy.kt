package com.ahcrazy.video2.core.media

import com.ahcrazy.video2.core.util.LangCodes

/** One audio track of a file as the platform reports it ([language] is the container's code, "eng", "ara", "und" or null). */
data class AudioTrackInfo(val index: Int, val language: String?, val channels: Int)

/**
 * Which language to listen to when a file has several audio tracks: [prefer] is the language the user said the video speaks
 * (null or "auto" when unknown) and [avoid] is the language the dub or translation is going into, whose track is only chosen when
 * nothing else is there (a dual-audio file that already carries Arabic must not be transcribed from its Arabic track).
 */
data class AudioChoice(val prefer: String?, val avoid: String?)

object AudioTrackPolicy {
    /** The [AudioTrackInfo.index] to read, or null when the file has no audio track. Without a better reason the first track is read, as before. */
    fun pick(tracks: List<AudioTrackInfo>, choice: AudioChoice?): Int? {
        if (tracks.isEmpty()) return null
        val first = tracks.first().index
        if (choice == null || tracks.size == 1) return first
        val prefer = LangCodes.twoLetter(choice.prefer)
        if (prefer.isNotEmpty()) tracks.firstOrNull { LangCodes.twoLetter(it.language) == prefer }?.let { return it.index }
        val avoid = LangCodes.twoLetter(choice.avoid)
        // A track of unknown language is not the avoided one, so it is a fine second choice.
        if (avoid.isNotEmpty()) tracks.firstOrNull { LangCodes.twoLetter(it.language) != avoid }?.let { return it.index }
        return first
    }
}
