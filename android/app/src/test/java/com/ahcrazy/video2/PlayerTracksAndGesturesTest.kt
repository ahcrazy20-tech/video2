package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.GestureAxis
import com.ahcrazy.video2.core.util.LangCodes
import com.ahcrazy.video2.core.util.PictureGesture
import com.ahcrazy.video2.core.util.TrackLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTracksAndGesturesTest {
    @Test fun containerLanguageCodesBecomeTwoLetterCodes() {
        assertEquals("en", LangCodes.twoLetter("eng"))
        assertEquals("ar", LangCodes.twoLetter("ARA"))
        assertEquals("fr", LangCodes.twoLetter("fre"))
        assertEquals("fr", LangCodes.twoLetter("fra"))
        assertEquals("en", LangCodes.twoLetter("en-US"))
        assertEquals("pt", LangCodes.twoLetter("pt_BR"))
        assertEquals("ja", LangCodes.twoLetter(" jpn "))
    }

    @Test fun unknownLanguageCodesGiveNothing() {
        listOf(null, "", "und", "zxx", "mul", "xyz", "english", "1a").forEach { assertEquals("", LangCodes.twoLetter(it)) }
        assertFalse(LangCodes.same("und", "und"))
        assertTrue(LangCodes.same("eng", "en-GB"))
        assertFalse(LangCodes.same("eng", "ara"))
    }

    @Test fun trackLabelsNameTheLanguageAndChannels() {
        assertEquals("English · 5.1", TrackLabels.label("eng", null, 6, ar = false, position = 1))
        assertEquals("العربية · 2.0", TrackLabels.label("ara", null, 2, ar = true, position = 2))
        // The file's own name is added when it says more than the language; a name equal to the language is not repeated.
        assertEquals("English · Commentary · 2.0", TrackLabels.label("eng", "Commentary", 2, ar = false, position = 3))
        assertEquals("English · 2.0", TrackLabels.label("eng", "english", 2, ar = false, position = 3))
    }

    @Test fun aTrackWithNoInformationIsNumbered() {
        assertEquals("Track 4", TrackLabels.label("und", null, 0, ar = false, position = 4))
        assertEquals("مسار 2", TrackLabels.label(null, " ", -1, ar = true, position = 2))
        assertNull(TrackLabels.channelText(0))
        assertEquals("7.1", TrackLabels.channelText(8))
        assertEquals("3ch", TrackLabels.channelText(3))
    }

    @Test fun aMostlySidewaysMoveSeeksAndAnUpDownMoveChangesALevel() {
        assertEquals(GestureAxis.HORIZONTAL, PictureGesture.axis(40f, 5f))
        assertEquals(GestureAxis.VERTICAL, PictureGesture.axis(5f, -40f))
        // A diagonal move is treated as up/down, so a slightly crooked brightness swipe never seeks by accident.
        assertEquals(GestureAxis.VERTICAL, PictureGesture.axis(30f, 28f))
        assertTrue(PictureGesture.isBrightnessSide(100f, 1000f))
        assertFalse(PictureGesture.isBrightnessSide(600f, 1000f))
    }

    @Test fun seekSpanFollowsTheVideoLengthWithinLimits() {
        assertEquals(300_000L, PictureGesture.seekSpan(2 * 3600_000L))
        assertEquals(60_000L, PictureGesture.seekSpan(3 * 60_000L))
        assertEquals(240_000L, PictureGesture.seekSpan(16 * 60_000L))
    }

    @Test fun aSidewaysDragLandsInsideTheVideo() {
        val hour = 3600_000L
        // Half of the width on a one hour video is half of the 5 minute span.
        assertEquals(10 * 60_000L + 150_000L, PictureGesture.seekTarget(10 * 60_000L, 500f, 1000f, hour))
        assertEquals(10 * 60_000L - 150_000L, PictureGesture.seekTarget(10 * 60_000L, -500f, 1000f, hour))
        assertEquals(0L, PictureGesture.seekTarget(30_000L, -900f, 1000f, hour))
        assertEquals(hour, PictureGesture.seekTarget(hour - 10_000L, 900f, 1000f, hour))
        assertEquals(7_000L, PictureGesture.seekTarget(7_000L, 300f, 0f, hour))
        assertEquals(7_000L, PictureGesture.seekTarget(7_000L, 300f, 1000f, 0L))
    }

    @Test fun levelsStayBetweenZeroAndOne() {
        // Dragging up by 80% of the height covers the whole range.
        assertEquals(1f, PictureGesture.level(0f, 800f, 1000f), 0.001f)
        assertEquals(0.5f, PictureGesture.level(0f, 400f, 1000f), 0.001f)
        assertEquals(0f, PictureGesture.level(0.2f, -900f, 1000f), 0.001f)
        assertEquals(1f, PictureGesture.level(0.9f, 900f, 1000f), 0.001f)
        assertEquals(0.4f, PictureGesture.level(0.4f, 100f, 0f), 0.001f)
        assertEquals(50, PictureGesture.percent(0.5f))
        assertEquals(100, PictureGesture.percent(1.4f))
        assertEquals(0, PictureGesture.percent(-1f))
    }

    @Test fun theSeekIndicatorShowsASignedClock() {
        assertEquals("+0:23", PictureGesture.signedClock(23_000L))
        assertEquals("−1:05", PictureGesture.signedClock(-65_000L))
        assertEquals("+0:00", PictureGesture.signedClock(0L))
    }
}
