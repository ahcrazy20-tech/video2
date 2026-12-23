package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class DubLevelTest {
    private fun tone(amplitude: Float, frames: Int = 16_000) = ShortArray(frames) { (amplitude * 32767 * sin(2 * PI * 220 * it / 16_000)).toInt().toShort() }
    private fun rms(p: ShortArray) = DubLevel.measure(p).first

    @Test fun quietAndLoudVoicesMeetAtTheSameLevel() {
        val quiet = DubLevel.apply(tone(0.07f))
        val loud = DubLevel.apply(tone(0.3f))
        assertEquals(DubLevel.TARGET_RMS.toDouble(), rms(quiet).toDouble(), 0.012)
        assertEquals(DubLevel.TARGET_RMS.toDouble(), rms(loud).toDouble(), 0.012)
    }

    @Test fun changeIsLimitedAndNeverClips() {
        val veryQuiet = tone(0.004f)               // below the speech gate: left alone
        assertEquals(1f, DubLevel.gainFor(veryQuiet), 0f)
        val peaky = tone(0.03f)
        peaky[8_000] = 19_600                      // one loud click: raising the level must stop before it passes the ceiling
        val out = DubLevel.apply(peaky)
        assertTrue(DubLevel.gainFor(peaky) > 1f)
        assertTrue(out.maxOf { kotlin.math.abs(it.toInt()) } <= 0.951 * 32768)
    }

    @Test fun silenceAndShortClipsAreUntouched() {
        assertEquals(1f, DubLevel.gainFor(ShortArray(8_000)), 0f)
        assertEquals(1f, DubLevel.gainFor(tone(0.3f, 400)), 0f)
    }

    @Test fun overlapIsBentNotCut() {
        assertEquals(3000, DubLevel.softSum(1000, 2000))
        val s = DubLevel.softSum(30_000, 30_000)
        assertTrue(s in 30_000..32_767)
        assertEquals(-s, DubLevel.softSum(-30_000, -30_000))
    }
}
