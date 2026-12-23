package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.core.dubbing.canonicalWav
import com.ahcrazy.video2.core.dubbing.pcmToWav
import com.ahcrazy.video2.core.dubbing.readBatchWav
import com.ahcrazy.video2.core.dubbing.splitBatchPcm
import com.ahcrazy.video2.data.dubbing.TtsJob
import com.ahcrazy.video2.data.dubbing.batchJobs
import com.ahcrazy.video2.data.dubbing.halveBatch
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpeechSplitTest {
    private val rate = 24_000

    /** Fake speech: a voiced buzz for [ms] milliseconds with a little amplitude wobble (so it is not a pure tone). */
    private fun speech(ms: Int) = ShortArray(rate * ms / 1000) { i ->
        (6000 * sin(2 * PI * 180 * i / rate) * (0.6 + 0.4 * sin(2 * PI * 4 * i / rate))).toInt().toShort()
    }
    private fun silence(ms: Int) = ShortArray(rate * ms / 1000)
    private fun join(vararg parts: ShortArray) = parts.fold(ShortArray(0)) { a, b -> a + b }
    private fun ms(a: ShortArray) = a.size * 1000 / rate

    @Test fun fourLinesWithRealPausesComeBackAsFourClips() {
        val audio = join(silence(200), speech(1500), silence(600), speech(2200), silence(550), speech(1000), silence(700), speech(1800), silence(300))
        val parts = splitBatchPcm(audio, rate, listOf(30, 44, 20, 36))!!
        assertEquals(4, parts.size)
        listOf(1500, 2200, 1000, 1800).forEachIndexed { i, want -> assertTrue("part $i is ${ms(parts[i])} ms", ms(parts[i]) in want..(want + 100)) }
    }

    @Test fun shortCommaPausesInsideALineAreNotTakenForTheBoundary() {
        // Line 1 has a 120 ms breath in the middle; the real boundary is the 650 ms gap.
        val audio = join(speech(900), silence(120), speech(900), silence(650), speech(1800))
        val parts = splitBatchPcm(audio, rate, listOf(40, 40))!!
        assertEquals(2, parts.size)
        assertTrue(ms(parts[0]) in 1900..2100)
        assertTrue(ms(parts[1]) in 1800..1900)
    }

    @Test fun noPauseBetweenTheLinesMeansNoSplit() {
        assertNull(splitBatchPcm(join(speech(3000), silence(200)), rate, listOf(30, 30)))
    }

    @Test fun aBoundaryFarFromWhereTheTextLengthsPutItIsRejected() {
        // The only gap is at ~15% of the speech but the first line is supposed to be 60% of it.
        val audio = join(speech(600), silence(500), speech(3400))
        assertNull(splitBatchPcm(audio, rate, listOf(60, 40)))
    }

    @Test fun aPartThatIsTooLongForItsTextIsRejected() {
        val audio = join(speech(400), silence(500), speech(6000))
        assertNull(splitBatchPcm(audio, rate, listOf(60, 40)))
    }

    @Test fun silenceOnlyIsRejected() {
        assertNull(splitBatchPcm(silence(3000), rate, listOf(10, 10)))
    }

    @Test fun wavRoundTripKeepsTheSamples() {
        val s = speech(300)
        val back = readBatchWav(pcmToWav(rate, s))!!
        assertEquals(rate, back.rate)
        assertArrayEquals(s, back.samples)
    }

    private fun job(n: Int, voice: String = "Kore", text: String = "سطر رقم $n هنا", style: String = "", lang: String? = "ar-EG") =
        TtsJob(n, GeminiTake(voice, text, style, lang))

    @Test fun neighbouringLinesOfOneSpeakerAreBatchedUpToSix() {
        val out = batchJobs((1..14).map { job(it) }, (1..14).toList())
        assertEquals(listOf(6, 6, 2), out.map { it.numbers.size })
        assertEquals((1..6).toList(), out[0].numbers)
        assertTrue(out[0].take.text.contains("\n\n"))
        assertTrue(out[0].take.text.split("\n\n").all { it.last() in ".!?؟…:؛;" })
    }

    @Test fun aBatchClosesAtASentenceEndOnceItHasFourLines() {
        // every line ends a sentence: batches of 4, not 6
        val ended = (1..9).map { job(it, text = "سطر رقم $it هنا.") }
        assertEquals(listOf(4, 4, 1), batchJobs(ended, (1..9).toList()).map { it.numbers.size })
        // lines that run on into each other keep going up to the limit
        val running = (1..9).map { job(it, text = "سطر رقم $it هنا") }
        assertEquals(listOf(6, 3), batchJobs(running, (1..9).toList()).map { it.numbers.size })
    }

    @Test fun aRejectedBatchIsAskedAgainAsTwoSmallerOnesAndAPairLineByLine() {
        val six = batchJobs((1..6).map { job(it) }, (1..6).toList()).single()
        val halves = halveBatch(six.members)
        assertEquals(listOf(listOf(1, 2, 3), listOf(4, 5, 6)), halves.map { it.numbers })
        assertTrue(halves.all { it.isBatch })
        val five = halveBatch(batchJobs((1..5).map { job(it) }, (1..5).toList()).single().members)
        assertEquals(listOf(listOf(1, 2, 3), listOf(4, 5)), five.map { it.numbers })
        val pair = halveBatch(batchJobs((1..2).map { job(it) }, (1..2).toList()).single().members)
        assertEquals(listOf(listOf(1), listOf(2)), pair.map { it.numbers })
        assertTrue(pair.none { it.isBatch })
    }

    @Test fun anotherSpeakerInBetweenEndsTheBatchAndSingleLinesStaySingle() {
        val jobs = listOf(job(1), job(2), job(3, voice = "Puck"), job(4), job(5))
        val out = batchJobs(jobs, (1..5).toList())
        assertEquals(listOf(listOf(1, 2), listOf(3), listOf(4, 5)), out.map { it.numbers })
        assertFalse(out[1].isBatch)
    }

    @Test fun linesThatAreNotNextToEachOtherInThePlanAreNotBatched() {
        // Line 2 is already done, so 1 and 3 are not neighbours.
        val out = batchJobs(listOf(job(1), job(3)), (1..3).toList())
        assertEquals(listOf(listOf(1), listOf(3)), out.map { it.numbers })
    }

    @Test fun differentDeliveryOrLanguageNeverShareARequest() {
        val out = batchJobs(listOf(job(1, style = "calm"), job(2, style = "angry"), job(3, lang = null)), (1..3).toList())
        assertEquals(3, out.size)
    }

    @Test fun batchesRespectTheCharacterBudget() {
        val long = "ا".repeat(700)
        val out = batchJobs(listOf(job(1, text = long), job(2, text = long)), listOf(1, 2))
        assertEquals(2, out.size)
    }

    private fun rawWav(rate: Int, channels: Int, pcm: ShortArray, riffSize: Int, dataSize: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44 + pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(riffSize).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
            .putInt(rate).putInt(rate * 2 * channels).putShort((2 * channels).toShort()).putShort(16)
            .put("data".toByteArray()).putInt(dataSize)
        pcm.forEach { b.putShort(it) }
        return b.array()
    }

    @Test fun streamingWavHeadersWithPlaceholderSizesAreAccepted() {
        val s = speech(300)
        for (size in listOf(-1, 0)) {
            val clean = canonicalWav(rawWav(rate, 1, s, size, size))!!
            val back = readBatchWav(clean)!!
            assertEquals(rate, back.rate); assertArrayEquals(s, back.samples)
        }
    }

    @Test fun stereoIsMixedDownToMono() {
        val frames = 400
        val stereo = ShortArray(frames * 2) { if (it % 2 == 0) 1000 else 3000 }
        val back = readBatchWav(canonicalWav(rawWav(48_000, 2, stereo, 36 + stereo.size * 2, stereo.size * 2))!!)!!
        assertEquals(24_000, back.rate)
        assertEquals(frames / 2, back.samples.size)
        assertTrue(back.samples.all { it.toInt() == 2000 })
    }

    @Test fun nonWavBytesAreNotAccepted() {
        assertNull(canonicalWav(ByteArray(100) { 7 }))
        assertNull(canonicalWav("RIFF....WAVE".toByteArray() + ByteArray(60)))
    }
}
