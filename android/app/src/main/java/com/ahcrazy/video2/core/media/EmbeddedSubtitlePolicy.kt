package com.ahcrazy.video2.core.media

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.LangCodes
import com.ahcrazy.video2.core.util.SubtitleText
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** A subtitle sample read from inside a video file. [endSec] is null when the container does not say how long the text stays (the next sample ends it). */
data class EmbeddedCue(val startSec: Double, val endSec: Double?, val text: String)

/** The lines of one subtitle track stored in the file; [language] is a two-letter code or "" when the file does not say. */
data class EmbeddedTrack(val index: Int, val language: String, val cues: List<SubCue>)

/**
 * Subtitles stored inside a film (Matroska, MP4) are written by people and timed to the speech, so when a file has a full dialogue
 * track in the language of the video it is a better transcript than any speech model: exact words, exact names, no quota. This is the
 * pure part: cleaning the lines and judging which track, if any, can stand in for transcription.
 */
object EmbeddedSubtitlePolicy {
    /** A text that stays on screen without an end time is shown at most this long. */
    private const val OPEN_END_MAX_SEC = 7.0
    private const val OPEN_END_DEFAULT_SEC = 3.0
    /** A track of a video at least this long must average this many lines a minute (forced-subtitle and signs tracks are far below it). */
    private const val LONG_VIDEO_SEC = 300.0
    private const val MIN_PER_MINUTE = 2.0
    /** The lines must cover this share of the video, from the first to the last. */
    private const val MIN_SPAN = 0.6

    /** Ordered, cleaned lines numbered from 1: markup removed, one line each, blank samples dropped, an open end closed by the next sample. */
    fun toCues(raw: List<EmbeddedCue>): List<SubCue> {
        val sorted = raw.sortedBy { it.startSec }
        val out = ArrayList<SubCue>(sorted.size)
        for ((i, item) in sorted.withIndex()) {
            val text = SubtitleText.oneLine(SubtitleText.stripMarkup(item.text))
            if (text.isBlank()) continue
            val nextStart = sorted.getOrNull(i + 1)?.startSec
            var end = item.endSec
                ?: (nextStart?.let { min(it, item.startSec + OPEN_END_MAX_SEC) } ?: (item.startSec + OPEN_END_DEFAULT_SEC))
            if (end <= item.startSec) end = item.startSec + OPEN_END_DEFAULT_SEC
            val previous = out.lastOrNull()
            // A styled track often repeats the same text twice on top of each other (a shadow layer): keep one.
            if (previous != null && previous.original == text && item.startSec < previous.endSec) {
                out[out.lastIndex] = previous.copy(endSec = max(previous.endSec, end))
                continue
            }
            out += SubCue(out.size + 1, item.startSec, end, text)
        }
        return out
    }

    /** True when the lines look like the whole dialogue of a video [durationSec] long (0 when unknown) and not a few signs or forced lines. */
    fun looksLikeDialogue(cues: List<SubCue>, durationSec: Double): Boolean {
        if (cues.isEmpty()) return false
        val duration = if (durationSec > 0) durationSec else cues.last().endSec
        if (duration <= 0) return false
        val needed = min(10, max(2, ceil(duration / 12.0).toInt()))
        if (cues.size < needed) return false
        if (duration >= LONG_VIDEO_SEC && cues.size / (duration / 60.0) < MIN_PER_MINUTE) return false
        return (cues.last().endSec - cues.first().startSec) >= duration * MIN_SPAN
    }

    /**
     * The track to use as the transcript, or null (the video is then transcribed as usual). A track of the language the user named is
     * the only candidate when [source] is a language; with [source] "auto" or blank the language of the audio ([spoken]) goes first,
     * then the longest track. Tracks without a language, in [target] (a translation, not the original) or too thin are never used.
     */
    fun choose(tracks: List<EmbeddedTrack>, source: String?, target: String?, spoken: String?, durationSec: Double): EmbeddedTrack? {
        val wanted = LangCodes.twoLetter(source)
        val into = LangCodes.twoLetter(target)
        val heard = LangCodes.twoLetter(spoken)
        return tracks
            .filter { it.language.isNotEmpty() && it.language != into && (wanted.isEmpty() || it.language == wanted) && looksLikeDialogue(it.cues, durationSec) }
            .sortedWith(compareByDescending<EmbeddedTrack> { heard.isNotEmpty() && it.language == heard }.thenByDescending { it.cues.size })
            .firstOrNull()
    }
}
