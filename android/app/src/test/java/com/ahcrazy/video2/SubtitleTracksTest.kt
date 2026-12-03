package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.SubtitleTrack
import com.ahcrazy.video2.core.util.SubtitleTracks
import com.ahcrazy.video2.data.SubtitleFetcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleTracksTest {
    @Test fun readsTtmlWithClockAndOffsetTimes() {
        val ttml = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml"><body><div>
            <p begin="00:00:01.000" end="00:00:02.500">Hello<br/>there</p>
            <p begin="3.5s" dur="1s"><span>Second &amp; last</span></p></div></body></tt>"""
        val cues = SubtitleTracks.parse(ttml)
        assertEquals(2, cues.size)
        assertEquals("Hello\nthere", cues[0].original); assertEquals(2.5, cues[0].endSec, 0.001)
        assertEquals(3.5, cues[1].startSec, 0.001); assertEquals(4.5, cues[1].endSec, 0.001); assertEquals("Second & last", cues[1].original)
    }

    @Test fun findsFormatFromQueryAndTtmlExtension() {
        assertEquals("vtt", SubtitleTracks.formatOf("https://x.test/api/captions?id=1&format=vtt"))
        assertEquals("srt", SubtitleTracks.formatOf("https://x.test/c?fmt=srt&lang=en"))
        assertEquals("ttml", SubtitleTracks.formatOf("https://x.test/a/en.dfxp"))
        assertNull(SubtitleTracks.formatOf("https://x.test/video.mp4"))
    }

    @Test fun manualLinkNeedsHttpAndFallsBackToVtt() {
        assertNull(SubtitleTracks.fromManual("not a link"))
        assertEquals("vtt", SubtitleTracks.fromManual("https://x.test/subs/get?id=7")!!.format)
        assertEquals("srt", SubtitleTracks.fromManual("https://x.test/subs/en.srt")!!.format)
    }

    @Test fun readsWebVttWithHeaderNotesIdsSettingsAndTags() {
        val vtt = """
            WEBVTT - title

            NOTE a comment

            1
            00:00:01.000 --> 00:00:03.500 align:start position:0%
            <v Ann>Hello &amp; <i>welcome</i>

            01:02.000 --> 01:04.250
            Second
            line
        """.trimIndent()
        val cues = SubtitleTracks.parse(vtt)
        assertEquals(2, cues.size)
        assertEquals(1.0, cues[0].startSec, 0.001); assertEquals(3.5, cues[0].endSec, 0.001)
        assertEquals("Hello & welcome", cues[0].original)
        assertEquals(62.0, cues[1].startSec, 0.001); assertEquals("Second\nline", cues[1].original)
    }

    @Test fun srtTextStillGoesThroughTheSrtReader() {
        assertEquals("Hi", SubtitleTracks.parse("1\n00:00:01,000 --> 00:00:02,000\nHi\n").single().original)
    }

    @Test fun languageFromReportOrFromTheFileName() {
        assertEquals("en", SubtitleTracks.normalizeLang("en-US"))
        assertEquals("pt", SubtitleTracks.normalizeLang("pt_BR"))
        assertEquals("", SubtitleTracks.normalizeLang("English subtitles"))
        assertEquals("ar", SubtitleTracks.guessLang("https://x.com/subs/movie.ar.vtt"))
        assertEquals("fr", SubtitleTracks.guessLang("https://x.com/captions_fr.srt?token=1"))
        assertEquals("es", SubtitleTracks.guessLang("https://x.com/c.vtt?lang=es"))
        assertEquals("", SubtitleTracks.guessLang("https://x.com/a1b2.vtt"))
        assertEquals("ar", SubtitleTracks.fromReport("https://x.com/t.vtt", "ar-EG", "Arabic")!!.lang)
        assertNull(SubtitleTracks.fromReport("https://x.com/video.mp4", "en", null))
    }

    @Test fun hlsMasterAndPlaylistUrlsAreMadeAbsolute() {
        val master = "#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"English\",LANGUAGE=\"en\",URI=\"subs/en.m3u8\"\n" +
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"a.m3u8\"\n"
        val tracks = SubtitleTracks.hlsMasterSubtitles(master, "https://cdn.test/v/master.m3u8")
        assertEquals(listOf(SubtitleTrack("https://cdn.test/v/subs/en.m3u8", "en", "English", "hls")), tracks)
        assertEquals(listOf("https://cdn.test/v/subs/s0.vtt", "https://cdn.test/v/subs/s1.vtt"),
            SubtitleTracks.hlsSegmentUrls("#EXTM3U\n#EXTINF:6,\ns0.vtt\n#EXTINF:6,\ns1.vtt\n#EXT-X-ENDLIST", "https://cdn.test/v/subs/en.m3u8"))
    }

    @Test fun piecesAreJoinedWithoutRepeatedCues() {
        val a = SubtitleTracks.parseVtt("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nOne\n\n00:00:05.000 --> 00:00:06.000\nTwo")
        val b = SubtitleTracks.parseVtt("WEBVTT\n\n00:00:05.000 --> 00:00:06.000\nTwo\n\n00:00:09.000 --> 00:00:10.000\nThree")
        assertEquals(listOf("One", "Two", "Three"), SubtitleTracks.mergePieces(listOf(a, b)).map { it.original })
    }

    @Test fun defaultsPreferArabicAndEnglishAndKeysNeverClash() {
        val tracks = listOf(SubtitleTrack("u1", "fr", "", "vtt"), SubtitleTrack("u2", "en", "", "vtt"),
            SubtitleTrack("u3", "ar", "", "vtt"), SubtitleTrack("u4", "en", "", "vtt"))
        assertEquals(setOf("u2", "u3"), SubtitleTracks.defaultSelection(tracks))
        assertEquals(setOf("u1"), SubtitleTracks.defaultSelection(tracks.take(1)))
        assertEquals(listOf("fr", "en", "ar", "en-2"), SubtitleTracks.keysFor(tracks))
    }

    @Test fun arabicTrackBecomesTheTranslationAndAnotherLanguageTheOriginal() {
        val bound = SubtitleFetcher.bind(emptyMap(), mapOf("en" to "/e.srt", "ar" to "/a.srt"))
        assertEquals("/a.srt", bound["target"]); assertEquals("/e.srt", bound["orig"])
        assertEquals("ar", SubtitleFetcher.bindTarget(null, mapOf("ar" to "/a.srt")))
        assertEquals(mapOf("target" to "/a.srt", "orig" to "/a.srt"), SubtitleFetcher.bind(emptyMap(), mapOf("ar" to "/a.srt")))
        assertEquals(mapOf("orig" to "/e.srt"), SubtitleFetcher.bind(emptyMap(), mapOf("en" to "/e.srt")))
    }
}

class TrackEditTest {
    @org.junit.Test fun timesRoundTripAndBadTextIsRejected() {
        org.junit.Assert.assertEquals("1:23.500", com.ahcrazy.video2.core.util.TrackEdit.formatTime(83.5))
        org.junit.Assert.assertEquals("1:02:03.000", com.ahcrazy.video2.core.util.TrackEdit.formatTime(3723.0))
        val parse = com.ahcrazy.video2.core.util.TrackEdit::parseTime
        org.junit.Assert.assertEquals(83.5, parse("1:23.5")!!, 0.001)
        org.junit.Assert.assertEquals(83.5, parse("00:01:23,500")!!, 0.001)
        org.junit.Assert.assertEquals(12.0, parse("12")!!, 0.001)
        org.junit.Assert.assertNull(parse("abc")); org.junit.Assert.assertNull(parse("1:2:3:4")); org.junit.Assert.assertNull(parse("-5"))
    }

    @org.junit.Test fun editDeleteAndNormalize() {
        val c = listOf(com.ahcrazy.video2.core.model.SubCue(0, 5.0, 6.0, original = "b"), com.ahcrazy.video2.core.model.SubCue(1, 1.0, 2.0, original = "a"),
            com.ahcrazy.video2.core.model.SubCue(2, 3.0, 4.0, original = " "))
        org.junit.Assert.assertNull(com.ahcrazy.video2.core.util.TrackEdit.edit(c, 0, "x", 6.0, 5.0))
        org.junit.Assert.assertEquals("x", com.ahcrazy.video2.core.util.TrackEdit.edit(c, 0, " x ", 5.0, 7.0)!![0].original)
        org.junit.Assert.assertEquals(2, com.ahcrazy.video2.core.util.TrackEdit.delete(c, 0).size)
        org.junit.Assert.assertEquals(listOf("a", "b"), com.ahcrazy.video2.core.util.TrackEdit.normalized(c).map { it.original })
    }
}
