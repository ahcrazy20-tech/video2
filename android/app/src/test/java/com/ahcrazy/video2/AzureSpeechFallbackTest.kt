package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiCharacter
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiMatch
import com.ahcrazy.video2.core.dubbing.GeminiPerformance
import com.ahcrazy.video2.core.dubbing.GeminiReaction
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.core.dubbing.geminiPresets
import com.ahcrazy.video2.data.dubbing.azureFallbackSsml
import org.junit.Assert.assertTrue
import org.junit.Test

class AzureSpeechFallbackTest {
    private fun direction(registers: List<GeminiRegister>): GeminiDirection {
        val cast = registers.mapIndexed { i, r -> GeminiCharacter(i + 1, r, geminiPresets.filter { it.register == r }[i % 2]) }
        return GeminiDirection(cast, registers.indices.associate { it + 1 to GeminiMatch(it + 1, false) },
            mapOf(1 to GeminiPerformance(GeminiTone.WARM, GeminiReaction.LAUGH, true)))
    }

    @Test fun arabicMaleAndFemaleSpeakersGetEgyptianVoicesOfTheirGender() {
        val d = direction(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE))
        val male = azureFallbackSsml(d, DubLine(1, 0, 2000, "أهلا يا صاحبي"))
        val female = azureFallbackSsml(d, DubLine(2, 0, 2000, "أهلا يا صاحبي"))
        assertTrue(male, male.contains("name='ar-EG-ShakirNeural'") && male.contains("xml:lang='ar-EG'"))
        assertTrue(female, female.contains("name='ar-EG-SalmaNeural'"))
    }

    @Test fun textIsEscapedAndNeverBecomesSsml() {
        val d = direction(listOf(GeminiRegister.MASCULINE))
        val ssml = azureFallbackSsml(d, DubLine(1, 0, 2000, "مرحبا <break time='9s'/> & سلام"))
        assertTrue(ssml, !ssml.contains("<break") && ssml.contains("&amp;"))
    }

    @Test fun deliveryToneShapesPitchSpeedAndVolume() {
        val d = direction(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE))
        val warm = azureFallbackSsml(d, DubLine(1, 0, 2000, "أهلا"))
        assertTrue(warm, warm.contains("rate='-5%'") && warm.contains("volume='+0%'"))
        val plain = azureFallbackSsml(d, DubLine(2, 0, 2000, "أهلا"))
        assertTrue(plain, !plain.contains("rate="))
        val whisper = com.ahcrazy.video2.data.dubbing.edgeSsml(
            com.ahcrazy.video2.data.dubbing.EdgeVoice("ar-EG-SalmaNeural", 0), "x", "ar-EG", GeminiTone.WHISPERED)
        assertTrue(whisper, whisper.contains("volume='-40%'"))
    }
}
