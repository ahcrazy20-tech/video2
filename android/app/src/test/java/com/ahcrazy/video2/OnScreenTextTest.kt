package com.ahcrazy.video2

import com.ahcrazy.video2.data.OnScreenText
import com.ahcrazy.video2.data.SeenText
import com.ahcrazy.video2.data.VideoFrame
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnScreenTextTest {
    private fun frames(vararg t: Double) = t.map { VideoFrame(it, ByteArray(0)) }

    @Test fun frameCountFollowsLengthAndIsCapped() {
        assertEquals(1, OnScreenText.frameTimes(5.0).size)
        assertEquals(10, OnScreenText.frameTimes(120.0).size)
        assertEquals(OnScreenText.MAX_FRAMES, OnScreenText.frameTimes(36_000.0).size)
        assertTrue(OnScreenText.frameTimes(0.0).isEmpty())
    }

    @Test fun parsesAndSnapsToRealFramesAndDropsNoise() {
        val reply = """[{"time":"00:13","original":"EXIT","translated":"خروج"},
            {"time":"00:30","original":"x","translated":"y"},
            {"time":"00:05","original":"OPEN","translated":"open"},
            {"time":"09:59","original":"STOP","translated":"قف"}]"""
        val seen = OnScreenText.parse(reply, frames(12.5, 24.5))
        assertEquals(1, seen.size)
        assertEquals(12.5, seen[0].timeSec, 0.001)
        assertEquals("خروج", seen[0].translated)
    }

    @Test fun badReplyGivesNothing() = assertTrue(OnScreenText.parse("not json", frames(1.0)).isEmpty())

    @Test fun sameTextInNeighbouringStillsIsOneLongerCue() {
        val seen = listOf(SeenText(10.0, "EXIT", "خروج"), SeenText(22.0, "EXIT", "خروج"), SeenText(46.0, "STOP", "قف"))
        val cues = OnScreenText.cues(seen, 100.0)
        assertEquals(2, cues.size)
        assertEquals(10.0, cues[0].startSec, 0.001)
        assertTrue(cues[0].endSec > 22.0)
        assertEquals("قف", cues[1].translated)
        assertTrue(cues[0].endSec <= cues[1].startSec)
    }

    @Test fun textsInOneStillAreStacked() {
        val cues = OnScreenText.cues(listOf(SeenText(5.0, "A", "ا"), SeenText(5.0, "B", "ب")), 60.0)
        assertEquals(1, cues.size)
        assertEquals("ا\nب", cues[0].translated)
    }

    @Test fun boxIsReadAndPlacementIsItsCentre() {
        val seen = OnScreenText.parse("""[{"time":"00:05","original":"EXIT","translated":"خروج","box":[100,200,300,600]},
            {"time":"00:05","original":"STOP","translated":"قف","box":[900,100,100,50]}]""", frames(5.0))
        assertArrayEquals(intArrayOf(100, 200, 300, 600), seen[0].box)
        assertNull(seen[1].box) // inverted box is ignored
        val placed = OnScreenText.placements(listOf(SeenText(5.0, "EXIT", "خروج", intArrayOf(100, 200, 300, 600)), SeenText(5.0, "STOP", "قف")), 60.0)
        assertEquals(1, placed.size)
        assertEquals(400, placed[0].x)
        assertEquals(200, placed[0].y)
    }
}
