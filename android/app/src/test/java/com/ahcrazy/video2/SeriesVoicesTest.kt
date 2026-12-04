package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.GeminiAttribution
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiMatch
import com.ahcrazy.video2.core.dubbing.GeminiPerformance
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiTrait
import com.ahcrazy.video2.core.dubbing.SeriesKey
import com.ahcrazy.video2.core.dubbing.SeriesVoices
import com.ahcrazy.video2.core.dubbing.directGeminiCast
import com.ahcrazy.video2.core.dubbing.withSeriesVoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SeriesVoicesTest {
    @Test fun episodesOfOneShowShareAKey() {
        assertEquals(SeriesKey.of("Money Heist S01E03 1080p"), SeriesKey.of("Money Heist - Episode 12 [WEB-DL]"))
        assertEquals(SeriesKey.of("مسلسل الاختيار الحلقة 5"), SeriesKey.of("مسلسل الاختيار الحلقة 12"))
        assertNull(SeriesKey.of("S01E02"))
    }

    private fun cast(): GeminiDirection {
        val matches = mapOf(1 to GeminiMatch(1, false), 2 to GeminiMatch(2, false))
        val guesses = mapOf(1 to listOf(GeminiRegister.MASCULINE, GeminiRegister.MASCULINE), 2 to listOf(GeminiRegister.FEMININE, GeminiRegister.FEMININE))
        return directGeminiCast(GeminiAttribution(matches, listOf(1, 2)), guesses,
            mapOf(1 to GeminiPerformance()), mapOf(1 to GeminiTrait.MATURE, 2 to GeminiTrait.WARM))
    }

    @Test fun learnedVoiceIsReusedForTheSameKindOfSpeakerAndKeepsGender() {
        val file = File.createTempFile("series", ".json")
        val first = cast()
        val chosen = first.cast.first { it.register == GeminiRegister.MASCULINE }
        val manual = first.withVoice(chosen.id, com.ahcrazy.video2.core.dubbing.geminiPresets.first { it.name == "Fenrir" })
        SeriesVoices(file).learn("Show Name Episode 1", manual)
        val learned = SeriesVoices(file).forTitle("Show Name Episode 7")
        val next = cast().withSeriesVoices(learned)
        val male = next.cast.first { it.register == GeminiRegister.MASCULINE }
        assertEquals("Fenrir", male.preset.name)
        assertEquals(false, male.overridden)
        assertNotEquals(cast().cast.first { it.register == GeminiRegister.MASCULINE }.preset.name, male.preset.name)
        assertEquals(GeminiRegister.FEMININE, next.cast.first { it.id == 2 }.register)
        file.delete()
    }
}
