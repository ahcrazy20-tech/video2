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

    @Test fun voiceAlreadyTalkingBeforeTheCueMovesTheLineEarlierButNeverIntoSteadyNoise() {
        val n = 2000
        val rms = FloatArray(n) { 0.0005f }
        for (f in 100..230) rms[f] = 0.05f      // line 1: starts with its cue
        for (f in 380..500) rms[f] = 0.05f      // line 2: the actor starts 0.2 s before the cue (4.0 s)
        for (f in 600..900) rms[f] = 0.05f      // line 3: steady sound from long before its cue (7.0 s): no clear start
        val bright = FloatArray(n) { rms[it] * 0.4f }
        val plan = DubPlan(listOf(
            DubLine(1, sec(1.0), sec(2.5), "a"), DubLine(2, sec(4.0), sec(5.0), "b"),
            DubLine(3, sec(7.0), sec(8.0), "c"), DubLine(4, sec(9.0), sec(9.5), "d")), sec(20.0))
        val out = CinematicFx.analyse(OriginalFeatures(rms, bright), plan)
        val early = out[2]?.shiftFrames ?: 0
        assertTrue("shift $early", early <= -(DUB_SAMPLE_RATE / 6) && early >= -(DUB_SAMPLE_RATE / 4))
        assertTrue((out[3]?.shiftFrames ?: 0) >= 0)
    }

    private fun rms(a: ShortArray, from: Int = 0, to: Int = a.size) = Math.sqrt((from until to).sumOf { (a[it] / 32768.0) * (a[it] / 32768.0) } / (to - from))
    private fun deltaDb(a: Double, b: Double) = 20 * Math.log10(b / a)

    @Test fun measuredLevelChangeStaysInsideTheCaps() {
        val speech = ShortArray(9600) { (Math.sin(it * 0.07) * 9000).toInt().toShort() }
        val extremes = listOf(LineFx(gainDb = 12f, drive = 0.6f), LineFx(gainDb = -20f), LineFx(wet = 0.35f, decaySec = 1.2f, gainDb = 12f),
            LineFx(wet = 0.35f, decaySec = 1.2f, lowpassHz = 3200, gainDb = -12f))
        for (fx in extremes) {
            val out = CinematicFx.apply(speech, fx, 12000)
            val d = deltaDb(rms(speech), rms(out, 0, speech.size))
            assertTrue("level change $d dB for $fx", d <= CinematicFx.MAX_BOOST_DB + 0.2 && d >= -CinematicFx.MAX_CUT_DB - 0.2)
            assertTrue(out.all { abs(it.toInt()) <= 32767 * CinematicFx.PEAK_CEILING + 1 })
        }
    }

    @Test fun echoTailNeverOutweighsTheSpeech() {
        val speech = ShortArray(9600) { (Math.sin(it * 0.05) * 12000).toInt().toShort() }
        val out = CinematicFx.apply(speech, LineFx(wet = 0.35f, decaySec = 1.2f), 12000)
        assertTrue(out.size > speech.size)
        val ratio = rms(out, speech.size, out.size) / rms(out, 0, speech.size)
        assertTrue("tail ratio $ratio", ratio <= CinematicFx.MAX_TAIL_RATIO + 0.02)
    }
}
