package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiCharacter
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiMatch
import com.ahcrazy.video2.core.dubbing.GeminiPerformance
import com.ahcrazy.video2.core.dubbing.GeminiReaction
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.geminiPresets
import com.ahcrazy.video2.data.dubbing.ChainedSpeechFallback
import com.ahcrazy.video2.data.dubbing.EdgeVoice
import com.ahcrazy.video2.data.dubbing.GeminiSpeechFallback
import com.ahcrazy.video2.data.dubbing.edgeAudioPayload
import com.ahcrazy.video2.data.dubbing.edgeSecMsGec
import com.ahcrazy.video2.data.dubbing.edgeSsml
import com.ahcrazy.video2.data.dubbing.edgeVoiceFor
import com.ahcrazy.video2.data.dubbing.edgeLanguageOf
import com.ahcrazy.video2.data.dubbing.edgeLanguages
import com.ahcrazy.video2.data.dubbing.edgeVoiceForLanguage
import com.ahcrazy.video2.data.dubbing.resampleLinear
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class EdgeTtsTest {
    @Test fun secMsGecIsTheSha256OfTheRoundedWindowsTicksAndTheClientToken() {
        // Same value as hashing "134444736000000000" + token (the time rounded down to 5 minutes).
        assertEquals("FF4C72425863FDF9E7916FF23CB0CDF80CB5C3B2162FC8B03C37EFEB82BB6C89", edgeSecMsGec(1_800_000_000_000L))
        assertEquals(edgeSecMsGec(1_800_000_000_000L), edgeSecMsGec(1_800_000_000_000L + 4 * 60_000L - 1))
        assertNotEquals(edgeSecMsGec(1_800_000_000_000L), edgeSecMsGec(1_800_000_000_000L + 5 * 60_000L))
    }

    @Test fun ssmlEscapesTheTextAndNamesTheVoiceAndPitch() {
        val ssml = edgeSsml(EdgeVoice("ar-EG-SalmaNeural", -18), "a < b & \"c\"", "ar-EG")
        assertTrue(ssml.contains("(ar-EG, SalmaNeural)"))
        assertTrue(ssml.contains("pitch='-18Hz'"))
        assertTrue(ssml.contains("a &lt; b &amp; &quot;c&quot;"))
        assertTrue(edgeSsml(EdgeVoice("ar-EG-ShakirNeural", 0), "x", "ar-EG").contains("pitch='+0Hz'"))
    }

    @Test fun onlyAudioFramesYieldAudioBytes() {
        fun frame(headers: String, body: ByteArray): ByteArray {
            val h = headers.toByteArray()
            return byteArrayOf((h.size shr 8).toByte(), h.size.toByte()) + h + body
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), edgeAudioPayload(frame("X-RequestId:1\r\nPath:audio\r\n", byteArrayOf(1, 2, 3))))
        assertNull(edgeAudioPayload(frame("Path:response\r\n", byteArrayOf(9))))
        assertNull(edgeAudioPayload(byteArrayOf(0)))
        assertNull(edgeAudioPayload(byteArrayOf(0, 99, 1)))
    }

    private fun direction(registers: List<GeminiRegister>): GeminiDirection {
        val cast = registers.mapIndexed { i, r -> GeminiCharacter(i + 1, r, geminiPresets.filter { it.register == r }[i % 2]) }
        return GeminiDirection(cast, registers.indices.associate { it + 1 to GeminiMatch(it + 1, false) },
            mapOf(1 to GeminiPerformance(GeminiTone.WARM, GeminiReaction.LAUGH, true)))
    }

    @Test fun maleStaysMaleAndFemaleStaysFemaleAndSameGenderSpeakersDifferInPitch() {
        val d = direction(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE, GeminiRegister.MASCULINE))
        val m1 = edgeVoiceFor(d, 1, true); val f = edgeVoiceFor(d, 2, true); val m2 = edgeVoiceFor(d, 3, true)
        assertEquals("ar-EG-ShakirNeural", m1.name); assertEquals("ar-EG-SalmaNeural", f.name); assertEquals("ar-EG-ShakirNeural", m2.name)
        assertNotEquals(m1.pitchHz, m2.pitchHz)
        assertEquals(m1, edgeVoiceFor(d, 1, true)) // a speaker keeps its voice
        assertEquals("en-US-GuyNeural", edgeVoiceFor(d, 1, false).name)
        assertEquals("en-US-AriaNeural", edgeVoiceFor(d, 2, false).name)
    }

    @Test fun thirdSpeakerOfAGenderGetsADifferentVoiceNotJustAPitch() {
        val d = direction(List(4) { GeminiRegister.MASCULINE })
        val names = (1..4).map { edgeVoiceFor(d, it, true).name }
        assertEquals("ar-EG-ShakirNeural", names[0]); assertEquals("ar-EG-ShakirNeural", names[1])
        assertEquals("ar-SA-HamedNeural", names[2]); assertEquals("ar-AE-HamdanNeural", names[3])
        assertEquals(edgeVoiceFor(d, 3, true), edgeVoiceFor(d, 3, true))
        assertNotEquals(edgeVoiceFor(d, 2, true), edgeVoiceFor(d, 4, true))
    }

    @Test fun detectsTheLanguageOfALineToSpeak() {
        assertEquals("ar", edgeLanguageOf("أهلا يا صاحبي عامل إيه"))
        assertEquals("ru", edgeLanguageOf("Привет, как дела у тебя"))
        assertEquals("hi", edgeLanguageOf("नमस्ते आप कैसे हैं"))
        assertEquals("ko", edgeLanguageOf("안녕하세요 만나서 반갑습니다"))
        assertEquals("ja", edgeLanguageOf("こんにちは、元気ですか"))
        assertEquals("zh", edgeLanguageOf("你好，你今天怎么样"))
        assertEquals("fr", edgeLanguageOf("Je ne sais pas pourquoi il est dans la maison"))
        assertEquals("es", edgeLanguageOf("No sé por qué es que se fue con su amigo"))
        assertEquals("de", edgeLanguageOf("Ich weiß nicht, ob das ein Problem ist und wir gehen"))
        assertEquals("en", edgeLanguageOf("Hello there, how are you doing today"))
        assertEquals("en", edgeLanguageOf("123 ..."))
    }

    @Test fun otherLanguagesKeepGenderAndSeparateSameGenderSpeakers() {
        val d = direction(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE, GeminiRegister.MASCULINE))
        val fr = edgeLanguages.getValue("fr")
        assertEquals("fr-FR-HenriNeural", edgeVoiceForLanguage(d, 1, fr).name)
        assertEquals("fr-FR-DeniseNeural", edgeVoiceForLanguage(d, 2, fr).name)
        assertNotEquals(edgeVoiceForLanguage(d, 1, fr).pitchHz, edgeVoiceForLanguage(d, 3, fr).pitchHz)
    }

    @Test fun resamplingKeepsDurationAndEndpoints() {
        val input = ShortArray(480) { (it * 10).toShort() }
        val out = resampleLinear(input, 48_000, 24_000)
        assertEquals(240, out.size)
        assertEquals(0, out.first().toInt())
        assertSame(input, resampleLinear(input, 24_000, 24_000))
    }

    private class Fake(val fail: DubFailure? = null) : GeminiSpeechFallback {
        override var active = false
        var calls = 0
        override suspend fun activate() { active = true }
        override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
            calls++
            fail?.let { throw it }
            return SpeechPcmHint.HEADER
        }
    }

    private val line = DubLine(1, 0, 24_000, "hi")

    @Test fun edgeSpeaksWhenGroqCannot_andGroqIsSkippedForTheNextLines() = runBlocking<Unit> {
        var now = 0L
        val groq = Fake(DubFailure(DubIssue.GROQ_TERMS)); val edge = Fake()
        val chain = ChainedSpeechFallback(groq, edge, validate = { _, _ -> }, now = { now })
        val d = direction(listOf(GeminiRegister.MASCULINE))
        repeat(3) { chain.synthesize(line, d, File("x")) }
        assertEquals(1, groq.calls) // asked once, then skipped
        assertEquals(3, edge.calls)
        now += 6 * 60_000L
        chain.synthesize(line, d, File("x"))
        assertEquals(2, groq.calls) // tried again after the pause
    }

    @Test fun theLiveVoiceSpeaksFirstAndOneUnreadLineDoesNotSwitchItOff() = runBlocking<Unit> {
        val groq = Fake(); val edge = Fake()
        val live = object : GeminiSpeechFallback {
            override var active = false
            val lines = mutableListOf<Int>()
            override suspend fun activate() { active = true }
            override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
                lines += line.number
                if (line.number == 2) throw DubFailure(DubIssue.SYNTHESIS, 2)
                return SpeechPcmHint.HEADER
            }
        }
        val chain = ChainedSpeechFallback(groq, edge, validate = { _, _ -> }, live = live)
        val d = direction(List(3) { GeminiRegister.MASCULINE })
        val engines = (1..3).map { n -> chain.synthesize(DubLine(n, 0, 24_000, "hi"), d, File("x")); chain.lastEngine }
        assertEquals(listOf("GeminiLive", "first", "GeminiLive"), engines)
        assertEquals(listOf(1, 2, 3), live.lines)
        assertEquals(1, groq.calls); assertEquals(0, edge.calls)
        // A speaker who already has lines from another engine keeps it.
        chain.prefer("Edge")
        chain.synthesize(line, d, File("x"))
        assertEquals("Edge", chain.lastEngine)
    }

    @Test fun withoutGroqEdgeIsTheOnlyFallback() = runBlocking<Unit> {
        val edge = Fake()
        ChainedSpeechFallback(null, edge, validate = { _, _ -> }).synthesize(line, direction(listOf(GeminiRegister.FEMININE)), File("x"))
        assertEquals(1, edge.calls)
        assertTrue(ChainedSpeechFallback(null, edge).active)
    }

    @Test fun offlineOnlySkipsCloudBackups() = runBlocking<Unit> {
        val groq = Fake(); val edge = Fake(); val offline = Fake()
        val chain = ChainedSpeechFallback(groq, edge, validate = { _, _ -> }, offline = offline, offlineOnly = true)
        repeat(2) { chain.synthesize(line, direction(listOf(GeminiRegister.MASCULINE)), File("x")) }
        assertEquals(2, offline.calls)
        assertEquals(0, groq.calls)
        assertEquals(0, edge.calls)
    }

    @Test fun groqAudioThatCannotBeReadFallsThroughToEdge() = runBlocking<Unit> {
        val groq = Fake(); val edge = Fake()
        var checks = 0
        val chain = ChainedSpeechFallback(groq, edge, validate = { _, _ -> if (checks++ == 0) throw DubFailure(DubIssue.AUDIO_FORMAT) })
        chain.synthesize(line, direction(listOf(GeminiRegister.MASCULINE)), File("x"))
        assertEquals(1, groq.calls); assertEquals(1, edge.calls)
    }

    @Test fun workingGroqIsUsedAndEdgeIsLeftAlone() = runBlocking<Unit> {
        val groq = Fake(); val edge = Fake()
        ChainedSpeechFallback(groq, edge, validate = { _, _ -> }).synthesize(line, direction(listOf(GeminiRegister.MASCULINE)), File("x"))
        assertEquals(1, groq.calls); assertEquals(0, edge.calls)
    }

    @Test fun thePhoneVoiceSpeaksWhenGroqAndEdgeBothFail_andEdgeIsSkippedAfterwards() = runBlocking<Unit> {
        var now = 0L
        val groq = Fake(DubFailure(DubIssue.GROQ_TERMS)); val edge = Fake(DubFailure(DubIssue.SYNTHESIS)); val phone = Fake()
        val chain = ChainedSpeechFallback(groq, edge, validate = { _, _ -> }, now = { now }, device = phone)
        val d = direction(listOf(GeminiRegister.MASCULINE))
        repeat(3) { chain.synthesize(line, d, File("x")) }
        assertEquals(1, groq.calls); assertEquals(1, edge.calls); assertEquals(3, phone.calls)
        assertEquals("GROQ_TERMS", chain.notes["Groq"]); assertEquals("SYNTHESIS", chain.notes["Edge"])
    }

    @Test fun whenEveryEngineFailsTheErrorSaysWhyForEachOne() = runBlocking<Unit> {
        val chain = ChainedSpeechFallback(Fake(DubFailure(DubIssue.GROQ_TERMS)), Fake(DubFailure(DubIssue.SYNTHESIS)), validate = { _, _ -> })
        val e = runCatching { chain.synthesize(line, direction(listOf(GeminiRegister.MASCULINE)), File("x")) }.exceptionOrNull()
        assertTrue(e is com.ahcrazy.video2.data.dubbing.EngineChainFailure)
        assertTrue(e!!.message!!.contains("Groq: GROQ_TERMS") && e.message!!.contains("Edge: SYNTHESIS"))
    }
}
