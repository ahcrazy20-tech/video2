package com.ahcrazy.video2

import com.ahcrazy.video2.core.media.AudioChoice
import com.ahcrazy.video2.core.media.AudioTrackInfo
import com.ahcrazy.video2.core.media.AudioTrackPolicy
import com.ahcrazy.video2.core.media.EmbeddedCue
import com.ahcrazy.video2.core.media.EmbeddedSubtitlePolicy
import com.ahcrazy.video2.core.media.EmbeddedTrack
import com.ahcrazy.video2.core.model.SubCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedTracksTest {
    private val dual = listOf(AudioTrackInfo(1, "ara", 2), AudioTrackInfo(2, "eng", 6), AudioTrackInfo(3, "und", 2))

    @Test fun theFirstAudioTrackIsReadWhenNothingSaysOtherwise() {
        assertEquals(1, AudioTrackPolicy.pick(dual, null))
        assertEquals(1, AudioTrackPolicy.pick(dual, AudioChoice(null, null)))
        assertEquals(7, AudioTrackPolicy.pick(listOf(AudioTrackInfo(7, "ara", 2)), AudioChoice("en", "ar")))
        assertNull(AudioTrackPolicy.pick(emptyList(), AudioChoice("en", "ar")))
    }

    @Test fun theLanguageTheUserNamedIsReadFirst() {
        assertEquals(2, AudioTrackPolicy.pick(dual, AudioChoice("en", "ar")))
        assertEquals(2, AudioTrackPolicy.pick(dual, AudioChoice("eng", null)))
        assertEquals(1, AudioTrackPolicy.pick(dual, AudioChoice("ar", null)))
    }

    @Test fun theTrackInTheTargetLanguageIsSkippedWhenAnotherExists() {
        // Auto language: the Arabic track must not be the source of an Arabic dub.
        assertEquals(2, AudioTrackPolicy.pick(dual, AudioChoice(null, "ar")))
        assertEquals(2, AudioTrackPolicy.pick(dual, AudioChoice("auto", "ara")))
        // A language the file does not have falls back to the same rule.
        assertEquals(2, AudioTrackPolicy.pick(dual, AudioChoice("ja", "ar")))
        // Only Arabic tracks: nothing else to read.
        assertEquals(4, AudioTrackPolicy.pick(listOf(AudioTrackInfo(4, "ara", 2), AudioTrackInfo(5, "ar", 2)), AudioChoice(null, "ar")))
    }

    private fun raw(vararg lines: Triple<Double, Double?, String>) = lines.map { EmbeddedCue(it.first, it.second, it.third) }

    @Test fun rawSamplesBecomeCleanNumberedLines() {
        val cues = EmbeddedSubtitlePolicy.toCues(raw(
            Triple(5.0, 7.0, "<i>Second line</i>"),
            Triple(1.0, 3.0, "{\\an8}First\nline"),
            Triple(9.0, 10.0, "  "),
        ))
        assertEquals(listOf("First line", "Second line"), cues.map { it.original })
        assertEquals(listOf(1, 2), cues.map { it.index })
        assertEquals(1.0, cues[0].startSec, 0.0001)
        assertEquals(3.0, cues[0].endSec, 0.0001)
    }

    @Test fun anOpenEndIsClosedByTheNextSampleOrCapped() {
        // mov_text style: each sample lasts until the next one; an empty sample is a gap.
        val cues = EmbeddedSubtitlePolicy.toCues(raw(
            Triple(10.0, null, "Hello"),
            Triple(12.5, null, ""),
            Triple(20.0, null, "Much later"),
            Triple(40.0, null, "Last"),
        ))
        assertEquals(listOf("Hello", "Much later", "Last"), cues.map { it.original })
        assertEquals(12.5, cues[0].endSec, 0.0001)
        // No next sample inside seven seconds: the line is shown for seven seconds at most.
        assertEquals(27.0, cues[1].endSec, 0.0001)
        assertEquals(43.0, cues[2].endSec, 0.0001)
    }

    @Test fun aRepeatedLayerOfTheSameTextIsKeptOnce() {
        val cues = EmbeddedSubtitlePolicy.toCues(raw(Triple(1.0, 3.0, "Same"), Triple(1.0, 3.5, "Same"), Triple(6.0, 8.0, "Same")))
        assertEquals(2, cues.size)
        assertEquals(3.5, cues[0].endSec, 0.0001)
    }

    @Test fun aEndBeforeTheStartIsRepaired() {
        val cues = EmbeddedSubtitlePolicy.toCues(raw(Triple(4.0, 4.0, "Odd")))
        assertTrue(cues.single().endSec > cues.single().startSec)
    }

    private fun lines(count: Int, from: Double, to: Double): List<SubCue> {
        val step = (to - from) / count
        return (0 until count).map { SubCue(it + 1, from + it * step, from + it * step + step * 0.8, "line $it") }
    }

    @Test fun aFullDialogueTrackIsRecognisedAndSignsOrForcedTracksAreNot() {
        val hour = 3600.0
        assertTrue(EmbeddedSubtitlePolicy.looksLikeDialogue(lines(900, 30.0, 3300.0), hour))
        // A forced-subtitles track of a film: a few dozen lines.
        assertFalse(EmbeddedSubtitlePolicy.looksLikeDialogue(lines(40, 300.0, 3000.0), hour))
        // A track that only covers the first part of the video.
        assertFalse(EmbeddedSubtitlePolicy.looksLikeDialogue(lines(300, 0.0, 900.0), hour))
        assertFalse(EmbeddedSubtitlePolicy.looksLikeDialogue(emptyList(), hour))
        // A short clip needs only a couple of lines.
        assertTrue(EmbeddedSubtitlePolicy.looksLikeDialogue(lines(3, 1.0, 28.0), 30.0))
    }

    private fun track(index: Int, language: String, count: Int) = EmbeddedTrack(index, language, lines(count, 20.0, 3300.0))

    @Test fun theTrackInTheVideosLanguageIsChosen() {
        val tracks = listOf(track(5, "ar", 800), track(6, "en", 850), track(7, "fr", 900), track(8, "en", 120))
        // The user named English: only English is a candidate, the longest of them.
        assertEquals(6, EmbeddedSubtitlePolicy.choose(tracks, "en", "ar", null, 3600.0)?.index)
        // Auto: the translation language is never a source; the audio's language goes first.
        assertEquals(6, EmbeddedSubtitlePolicy.choose(tracks, "auto", "ar", "eng", 3600.0)?.index)
        assertEquals(7, EmbeddedSubtitlePolicy.choose(tracks, "auto", "ar", "fr", 3600.0)?.index)
        // Auto with no hint: the longest non-Arabic track.
        assertEquals(7, EmbeddedSubtitlePolicy.choose(tracks, null, "ar", null, 3600.0)?.index)
    }

    @Test fun noTrackIsUsedWhenNothingFits() {
        assertNull(EmbeddedSubtitlePolicy.choose(listOf(track(1, "ar", 800)), "auto", "ar", null, 3600.0))
        assertNull(EmbeddedSubtitlePolicy.choose(listOf(track(1, "en", 800)), "ja", "ar", null, 3600.0))
        assertNull(EmbeddedSubtitlePolicy.choose(listOf(track(1, "", 800)), "auto", "ar", null, 3600.0))
        assertNull(EmbeddedSubtitlePolicy.choose(listOf(track(1, "en", 30)), "en", "ar", null, 3600.0))
        assertNull(EmbeddedSubtitlePolicy.choose(emptyList(), "en", "ar", null, 3600.0))
    }
}
