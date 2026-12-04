package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.*
import org.junit.Assert.*
import org.junit.Test

class VoiceCastingTest {
    private fun cast(register: GeminiRegister, trait: GeminiTrait): GeminiPreset {
        val attribution = GeminiAttribution(mapOf(1 to GeminiMatch(1, false)), listOf(1))
        val d = directGeminiCast(attribution, mapOf(1 to listOf(register, register)), emptyMap(), mapOf(1 to trait))
        return d.cast.single().preset
    }

    @Test fun traitPicksFittingVoiceInsideTheRightGender() {
        assertEquals("Gacrux", cast(GeminiRegister.FEMININE, GeminiTrait.MATURE).name)
        assertEquals("Leda", cast(GeminiRegister.FEMININE, GeminiTrait.YOUTHFUL).name)
        assertEquals("Orus", cast(GeminiRegister.MASCULINE, GeminiTrait.STERN).name)
        assertEquals("Puck", cast(GeminiRegister.MASCULINE, GeminiTrait.YOUTHFUL).name)
    }

    @Test fun traitNeverCrossesGender() {
        GeminiTrait.entries.forEach {
            assertEquals(GeminiRegister.MASCULINE, cast(GeminiRegister.MASCULINE, it).register)
            assertEquals(GeminiRegister.FEMININE, cast(GeminiRegister.FEMININE, it).register)
        }
    }

    @Test fun twoSpeakersWithSameTraitGetDifferentVoices() {
        val m = (1..2).associateWith { GeminiMatch(it, false) }
        val d = directGeminiCast(GeminiAttribution(m, listOf(1, 2)),
            mapOf(1 to listOf(GeminiRegister.MASCULINE), 2 to listOf(GeminiRegister.MASCULINE)), emptyMap(),
            mapOf(1 to GeminiTrait.STERN, 2 to GeminiTrait.STERN))
        assertNotEquals(d.cast[0].preset.name, d.cast[1].preset.name)
        assertEquals("Orus", d.cast[0].preset.name)
    }
}
