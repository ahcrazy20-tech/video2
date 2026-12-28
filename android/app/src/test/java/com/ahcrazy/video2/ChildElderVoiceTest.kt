package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ChildElderVoiceTest {
    private fun cast(register: GeminiRegister, trait: GeminiTrait): GeminiPreset {
        val attribution = GeminiAttribution(mapOf(1 to GeminiMatch(1, false)), listOf(1))
        return directGeminiCast(attribution, mapOf(1 to listOf(register, register)), emptyMap(), mapOf(1 to trait)).cast.single().preset
    }

    @Test fun aChildGetsTheLightestVoiceOfItsGenderAndAnElderTheDeepest() {
        assertEquals("Puck", cast(GeminiRegister.MASCULINE, GeminiTrait.CHILDLIKE).name)
        assertEquals("Leda", cast(GeminiRegister.FEMININE, GeminiTrait.CHILDLIKE).name)
        assertEquals("Charon", cast(GeminiRegister.MASCULINE, GeminiTrait.ELDERLY).name)
        assertEquals("Gacrux", cast(GeminiRegister.FEMININE, GeminiTrait.ELDERLY).name)
    }

    @Test fun theNewSoundsNeverCrossGender() {
        listOf(GeminiTrait.CHILDLIKE, GeminiTrait.ELDERLY).forEach {
            assertEquals(GeminiRegister.MASCULINE, cast(GeminiRegister.MASCULINE, it).register)
            assertEquals(GeminiRegister.FEMININE, cast(GeminiRegister.FEMININE, it).register)
        }
    }

    @Test fun onlyAChildOrAnElderAddsAPersonaToTheSpeechStyle() {
        assertTrue(personaStyle(GeminiTrait.CHILDLIKE).contains("child"))
        assertTrue(personaStyle(GeminiTrait.ELDERLY).contains("elderly"))
        listOf(null, GeminiTrait.NEUTRAL, GeminiTrait.YOUTHFUL, GeminiTrait.MATURE, GeminiTrait.STERN, GeminiTrait.WARM, GeminiTrait.LIVELY)
            .forEach { assertEquals("", personaStyle(it)) }
        assertEquals("a, b", joinStyle("a", "b"))
        assertEquals("b", joinStyle("", "b"))
        assertEquals("a", joinStyle("a", ""))
        assertEquals("", joinStyle("", ""))
    }

    private fun lineOf(number: Int) = DubLine(number, number * 3L * DUB_SAMPLE_RATE, (number * 3L + 2) * DUB_SAMPLE_RATE, "line $number")

    @Test fun theTakeOfAChildSpeakerCarriesTheChildStyleAndTheToneAfterIt() {
        val child = GeminiCharacter(1, GeminiRegister.FEMININE, geminiPresets.first { it.name == "Leda" }, trait = GeminiTrait.CHILDLIKE)
        val adult = GeminiCharacter(2, GeminiRegister.MASCULINE, geminiPresets.first { it.name == "Charon" })
        val direction = GeminiDirection(listOf(child, adult), mapOf(1 to GeminiMatch(1, false), 2 to GeminiMatch(2, false)),
            mapOf(1 to GeminiPerformance(GeminiTone.EXCITED), 2 to GeminiPerformance(GeminiTone.EXCITED)))
        val options = GeminiOptions(true, true, true)
        assertEquals(GeminiTrait.CHILDLIKE, direction.traitOfCue(1))
        assertEquals(GeminiTrait.NEUTRAL, direction.traitOfCue(2))
        assertEquals("${personaStyle(GeminiTrait.CHILDLIKE)}, excited, lively emphasis", direction.take(lineOf(1), options)?.style)
        assertEquals("excited, lively emphasis", direction.take(lineOf(2), options)?.style)
    }

    private fun voice(hz: Double, seconds: Double): ShortArray = ShortArray((PitchGender.RATE * seconds).toInt()) { i ->
        val t = i.toDouble() / PitchGender.RATE
        (6000 * sin(2 * PI * hz * t) + 3000 * sin(2 * PI * 2 * hz * t) + 1500 * sin(2 * PI * 3 * hz * t)).toInt().toShort()
    }

    private fun scene(trait: GeminiTrait): Triple<GeminiDirection, DubPlan, (Long, Int) -> ShortArray> {
        val lines = (1..4).map { lineOf(it) }
        val boy = GeminiCharacter(1, GeminiRegister.MASCULINE, geminiPresets.first { it.register == GeminiRegister.MASCULINE }, trait = trait)
        val direction = GeminiDirection(listOf(boy), lines.associate { it.number to GeminiMatch(1, false) }, emptyMap())
        val audio = voice(300.0, 20.0) // a boy's voice is high: as high as a woman's or higher
        return Triple(direction, DubPlan(lines, 20L * DUB_SAMPLE_RATE)) { from, count ->
            audio.copyOfRange(from.toInt().coerceAtMost(audio.size), (from + count).toInt().coerceAtMost(audio.size)) }
    }

    @Test fun aChildsHighPitchDoesNotTurnABoyIntoAGirl() {
        val (child, childPlan, childRead) = scene(GeminiTrait.CHILDLIKE)
        assertTrue(PitchGender.reconcile(child, PitchGender.speakerPitches(child, childPlan, childRead)).second.isEmpty())
        // The same pitch from a grown speaker is still read as a woman's voice, as before.
        val (adult, adultPlan, adultRead) = scene(GeminiTrait.NEUTRAL)
        val (fixed, changed) = PitchGender.reconcile(adult, PitchGender.speakerPitches(adult, adultPlan, adultRead))
        assertEquals(listOf(1), changed)
        assertEquals(GeminiRegister.FEMININE, fixed.cast.single().register)
    }
}
