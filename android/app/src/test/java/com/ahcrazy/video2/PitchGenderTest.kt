package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.GeminiCharacter
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiMatch
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.PitchGender
import com.ahcrazy.video2.core.dubbing.geminiPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class PitchGenderTest {
    /** A buzzy voice-like tone: a fundamental plus two harmonics, 16 kHz. */
    private fun voice(hz: Double, seconds: Double): ShortArray = ShortArray((PitchGender.RATE * seconds).toInt()) { i ->
        val t = i.toDouble() / PitchGender.RATE
        (6000 * sin(2 * PI * hz * t) + 3000 * sin(2 * PI * 2 * hz * t) + 1500 * sin(2 * PI * 3 * hz * t)).toInt().toShort()
    }

    @Test fun measuresMaleAndFemalePitch() {
        val male = PitchGender.medianPitchHz(voice(120.0, 2.0))!!
        val female = PitchGender.medianPitchHz(voice(210.0, 2.0))!!
        assertTrue("male $male", male in 110.0..130.0)
        assertTrue("female $female", female in 195.0..225.0)
        assertEquals(GeminiRegister.MASCULINE, PitchGender.registerOf(male))
        assertEquals(GeminiRegister.FEMININE, PitchGender.registerOf(female))
        assertNull(PitchGender.registerOf(172.0))
    }

    @Test fun silenceAndNoiseGiveNoPitch() {
        assertNull(PitchGender.medianPitchHz(ShortArray(32_000)))
        assertNull(PitchGender.medianPitchHz(ShortArray(100)))
    }

    private fun scene(modelSaid: GeminiRegister, hz: Double, overridden: Boolean = false): Triple<GeminiDirection, DubPlan, (Long, Int) -> ShortArray> {
        val lines = (1..4).map { DubLine(it, (it * 3L) * DUB_SAMPLE_RATE, (it * 3L + 2) * DUB_SAMPLE_RATE, "line $it") }
        val preset = geminiPresets.first { it.register == modelSaid }
        val direction = GeminiDirection(listOf(GeminiCharacter(1, modelSaid, preset, overridden)),
            lines.associate { it.number to GeminiMatch(1, false) }, emptyMap())
        val audio = voice(hz, 20.0)
        return Triple(direction, DubPlan(lines, 20L * DUB_SAMPLE_RATE)) { from, count ->
            audio.copyOfRange(from.toInt().coerceAtMost(audio.size), (from + count).toInt().coerceAtMost(audio.size)) }
    }

    @Test fun measurementOverridesAWrongModelGuess() {
        val (direction, plan, read) = scene(GeminiRegister.MASCULINE, 220.0)
        val pitches = PitchGender.speakerPitches(direction, plan, read)
        assertNotNull(pitches[1])
        val (fixed, changed) = PitchGender.reconcile(direction, pitches)
        assertEquals(listOf(1), changed)
        assertEquals(GeminiRegister.FEMININE, fixed.cast.single().preset.register)
    }

    @Test fun agreementAndManualChoicesAreLeftAlone() {
        val (d1, p1, r1) = scene(GeminiRegister.FEMININE, 220.0)
        assertTrue(PitchGender.reconcile(d1, PitchGender.speakerPitches(d1, p1, r1)).second.isEmpty())
        val (d2, p2, r2) = scene(GeminiRegister.MASCULINE, 220.0, overridden = true)
        assertTrue(PitchGender.reconcile(d2, PitchGender.speakerPitches(d2, p2, r2)).second.isEmpty())
    }
}
