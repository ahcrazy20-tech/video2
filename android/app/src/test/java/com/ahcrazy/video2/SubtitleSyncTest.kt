package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SubtitleSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Random

class SubtitleSyncTest {
    private val rate = 16_000

    /** Bursts of noise ("speech") at [starts] for [len] seconds each, on a quiet background. */
    private fun audio(totalSec: Int, starts: List<Double>, len: Double): ShortArray {
        val pcm = ShortArray(totalSec * rate)
        val rnd = Random(7)
        for (i in pcm.indices) pcm[i] = (rnd.nextGaussian() * 20).toInt().toShort()
        for (s in starts) {
            val from = (s * rate).toInt()
            val to = ((s + len) * rate).toInt().coerceAtMost(pcm.size)
            for (i in from until to) pcm[i] = (rnd.nextGaussian() * 4000).toInt().toShort()
        }
        return pcm
    }

    private fun cue(i: Int, start: Double, len: Double) = SubCue(i, start, start + len, "x", "y")

    // Irregular gaps so only the right shift fits.
    private val starts = listOf(3.0, 7.5, 9.0, 16.0, 21.5, 24.0, 33.0, 36.5, 44.0, 51.0, 52.5, 60.0, 66.5, 71.0, 79.0, 83.5, 90.0, 97.0, 101.5, 108.0)

    @Test fun findsALateCaptionFile() {
        // Speech is 2.5 s later than the captions say: the captions must be shown 2.5 s later.
        val pcm = audio(120, starts.map { it + 2.5 }, 2.0)
        val cues = starts.mapIndexed { i, s -> cue(i, s, 2.0) }
        val result = SubtitleSync.bestOffset(SubtitleSync.speechFrames(pcm), cues)
        assertNotNull(result)
        assertEquals(2500.0, result!!.offsetMs.toDouble(), 150.0)
    }

    @Test fun findsAnEarlyCaptionFile() {
        val pcm = audio(120, starts.map { it - 1.0 }.filter { it > 0 }, 2.0)
        val cues = starts.mapIndexed { i, s -> cue(i, s, 2.0) }
        val result = SubtitleSync.bestOffset(SubtitleSync.speechFrames(pcm), cues)
        assertNotNull(result)
        assertEquals(-1000.0, result!!.offsetMs.toDouble(), 150.0)
    }

    @Test fun silenceGivesNoAnswer() {
        val pcm = audio(120, emptyList(), 1.0)
        val cues = starts.mapIndexed { i, s -> cue(i, s, 2.0) }
        assertNull(SubtitleSync.bestOffset(SubtitleSync.speechFrames(pcm), cues))
    }
}
