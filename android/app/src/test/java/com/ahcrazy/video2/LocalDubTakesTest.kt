package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.monoPcm16Header
import com.ahcrazy.video2.data.dubbing.LocalDubTakes
import com.ahcrazy.video2.data.dubbing.SupertonicText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalDubTakesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun speech(out: File) {
        out.writeBytes(monoPcm16Header(24_000, 4) + byteArrayOf(1, 0, 2, 0))
    }

    @Test fun completedTakeSurvivesNewCacheInstanceButChangesDoNotReuseIt() = runBlocking {
        val dir = temp.newFolder("takes")
        val out = temp.newFile("cue.wav")
        val line = DubLine(1, 0, 24_000, "مرحبا")
        var calls = 0
        val synth: suspend (DubLine, File) -> SpeechPcmHint = { _, target ->
            calls++; speech(target); SpeechPcmHint.HEADER
        }
        assertEquals(SpeechPcmHint.HEADER, LocalDubTakes(dir, "M1-ar").get(line, out, synth))
        out.delete()
        assertEquals(SpeechPcmHint.HEADER, LocalDubTakes(dir, "M1-ar").get(line, out, synth))
        assertEquals(1, calls)
        assertTrue(out.isFile)
        LocalDubTakes(dir, "M1-ar").get(line.copy(text = "أهلا"), out, synth)
        LocalDubTakes(dir, "M1-ar").get(line.copy(end = 48_000), out, synth)
        LocalDubTakes(dir, "F1-ar").get(line, out, synth)
        assertEquals(4, calls)
    }

    @Test fun invalidAndSilentTakesAreNotReused() = runBlocking {
        val dir = temp.newFolder("invalid")
        val out = temp.newFile("cue.wav")
        val line = DubLine(1, 0, 24_000, "hello")
        val cache = LocalDubTakes(dir, "voice")
        cache.get(line, out) { _, target ->
            target.writeBytes(monoPcm16Header(24_000, 4) + ByteArray(4)); SpeechPcmHint.HEADER
        }
        assertTrue(dir.listFiles().orEmpty().isEmpty())
        cache.get(line, out) { _, target -> speech(target); SpeechPcmHint.HEADER }
        dir.listFiles().orEmpty().single().writeText("broken")
        var calls = 0
        LocalDubTakes(dir, "voice").get(line, out) { _, target -> calls++; speech(target); SpeechPcmHint.HEADER }
        assertEquals(1, calls)
    }

    @Test fun offlineNeuralCatalogRequiresDownloadAndNeverOffersInventedArabicDialect() {
        val missing = SupertonicText.catalog(false)
        assertNull(missing.resolve("ar", null, false))
        val ready = SupertonicText.catalog(true)
        assertEquals(listOf("ar"), ready.dialects("ar"))
        assertEquals(10, ready.forDialect("ar").size)
        assertFalse(ready.forDialect("ar").any { it.network || it.needsDownload })
        assertEquals(DubProvider.SUPERTONIC, ready.resolve("ar", "F2", false)?.provider)
        assertNull(ready.resolve("ar-EG", "F2", false))
    }

    @Test fun exceedingCacheBudgetDoesNotFailActualSpeech() = runBlocking {
        val dir = temp.newFolder("small")
        val out = temp.newFile("cue.wav")
        val result = LocalDubTakes(dir, "voice", 1).get(DubLine(1, 0, 24_000, "hi"), out) { _, target ->
            speech(target); SpeechPcmHint.HEADER
        }
        assertEquals(SpeechPcmHint.HEADER, result)
        assertTrue(out.length() > 1)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }
    @Test fun changingOnlyOneSpeakersVoiceRegeneratesOnlyTheirTakes() = runBlocking {
        val dir = temp.newFolder("cast")
        val out = temp.newFile("cast-cue.wav")
        val one = DubLine(1, 0, 24_000, "one")
        val two = DubLine(2, 24_000, 48_000, "two")
        var calls = 0
        val synth: suspend (DubLine, File) -> SpeechPcmHint = { _, target -> calls++; speech(target); SpeechPcmHint.HEADER }
        val cache = LocalDubTakes(dir, "cast-ar")
        cache.get(one, out, "M1", synth)
        cache.get(two, out, "F1", synth)
        val resumed = LocalDubTakes(dir, "cast-ar")
        resumed.get(one, out, "M2", synth)
        resumed.get(two, out, "F1", synth)
        assertEquals(3, calls)
    }
}
