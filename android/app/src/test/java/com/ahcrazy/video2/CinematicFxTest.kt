package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.CinematicFx
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.LineFx
import com.ahcrazy.video2.core.dubbing.OriginalFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CinematicFxTest {
    private fun sec(s: Double) = (s * DUB_SAMPLE_RATE).toLong()

    @Test fun neutralEffectLeavesSpeechUntouched() {
        val speech = ShortArray(2400) { (it % 100 * 50).toShort() }
        assertTrue(CinematicFx.apply(speech, LineFx(), 5000) === speech)
    }

    @Test fun reverbAddsAtMostTheAllowedTail() {
        val speech = ShortArray(4800) { if (it % 40 < 20) 8000 else -8000 }
        val out = CinematicFx.apply(speech, LineFx(wet = 0.3f, decaySec = 0.8f), 1000)
        assertEquals(speech.size + 1000, out.size)
        assertTrue(out.takeLast(500).any { it.toInt() != 0 })
        assertEquals(speech.size, CinematicFx.apply(speech, LineFx(wet = 0.3f, decaySec = 0.8f), 0).size)
    }

    @Test fun gainChangesLevelAndNeverClipsPastLimits() {
        val speech = ShortArray(2400) { 10000 }
        val loud = CinematicFx.apply(speech, LineFx(gainDb = 5f), 0)
        val soft = CinematicFx.apply(speech, LineFx(gainDb = -6f), 0)
        assertTrue(loud[100] > 10000 && soft[100] < 10000)
        val shout = CinematicFx.apply(ShortArray(2400) { 30000 }, LineFx(gainDb = 5f, drive = 0.6f), 0)
        assertTrue(shout.all { abs(it.toInt()) <= 32767 })
    }

    @Test fun laterVoiceStartInOriginalShiftsLineAndLoudLineGetsGain() {
        // 10 ms frames: silence until 1.2 s, then speech; a second, much louder line, then a quiet one
        val n = 2000
        val rms = FloatArray(n) { 0.0005f }
        for (f in 120..250) rms[f] = 0.05f
        for (f in 400..500) rms[f] = 0.2f
        for (f in 700..800) rms[f] = 0.05f
        for (f in 900..1000) rms[f] = 0.05f
        for (f in 1100..1200) rms[f] = 0.05f
        val bright = FloatArray(n) { rms[it] * 0.4f }
        val plan = DubPlan(listOf(
            DubLine(1, sec(1.0), sec(2.5), "a"), DubLine(2, sec(4.0), sec(5.0), "b"),
            DubLine(3, sec(7.0), sec(8.0), "c"), DubLine(4, sec(9.0), sec(10.0), "d"),
            DubLine(5, sec(11.0), sec(12.0), "e")), sec(20.0))
        val out = CinematicFx.analyse(OriginalFeatures(rms, bright), plan)
        assertTrue((out[1]?.shiftFrames ?: 0) > DUB_SAMPLE_RATE / 10)
        assertTrue((out[2]?.gainDb ?: 0f) > 2f)
    }
}
