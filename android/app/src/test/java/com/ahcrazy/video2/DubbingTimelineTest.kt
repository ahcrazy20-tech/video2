package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.SpeechPcm
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.TimedDubWav
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.data.dubbing.fitSpeech
import com.ahcrazy.video2.data.dubbing.renderDub
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin

class DubbingTimelineTest {
    @Test fun keepsEveryCueAtItsSrtTimeAndPadsGapsAndKnownVideoTail() = inDirectory { dir ->
        val cues = (0..306).map { i -> SubCue(i, 1.25 + i * .14, 1.35 + i * .14, "سطر $i") }
        val srt = SrtCodec.write(cues.reversed(), "original")
        val plan = planDub(SrtCodec.parse(srt), 45.0)
        val out = File(dir, "dub.wav")
        val scratch = File(dir, "cue.wav")
        val made = mutableListOf<String>()
        var progress = 0 to 0
        runBlocking {
            renderDub(plan, out, scratch, { line, file ->
                made += line.text
                writePcm16(file, shortArrayOf(11_000, 10_000, 9_000))
                SpeechPcmHint.HEADER
            }) { done, total -> progress = done to total }
        }
        assertEquals(cues.map { it.original }, made)
        assertEquals(307 to 307, progress)
        assertFalse(scratch.exists())
        val frames = 45 * DUB_SAMPLE_RATE
        val bytes = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", out.inputStream().use { it.readNBytes(4).toString(Charsets.US_ASCII) })
        assertEquals(36 + frames * 2, bytes.getInt(4))
        assertEquals(DUB_SAMPLE_RATE, bytes.getInt(24))
        assertEquals(frames * 2, bytes.getInt(40))
        assertEquals(44L + frames * 2L, out.length())
        val pcm = readSpeechWav(out).samples
        fun checkCue(at: Long) {
            assertEquals(0, pcm[at.toInt() - 1].toInt())
            assertEquals(11_000, pcm[at.toInt()].toInt())
            assertEquals(9_000, pcm[at.toInt() + 2].toInt())
            assertEquals(0, pcm[at.toInt() + 3].toInt())
        }
        assertEquals(0, pcm.first().toInt())
        assertEquals(1_250L * 24, plan.lines.first().start)
        assertEquals(44_090L * 24, plan.lines.last().start)
        plan.lines.forEach { checkCue(it.start) }
        assertEquals(0, pcm.last().toInt())
    }

    @Test fun aSilentVoiceResultLeavesOnlyThatLineUnspokenInsteadOfStoppingTheRender() = inDirectory { dir ->
        val plan = planDub(listOf(SubCue(0, 1.0, 2.0, "first"), SubCue(1, 3.0, 4.0, "silent one"), SubCue(2, 5.0, 6.0, "third")), 7.0)
        val report = runBlocking {
            renderDub(plan, File(dir, "silent.wav"), File(dir, "scratch.wav"), { line, file ->
                writePcm16(file, if (line.number == 2) ShortArray(2_000) else shortArrayOf(9_000, 8_000, 7_000))
                SpeechPcmHint.HEADER
            })
        }
        assertEquals(listOf(2), report.unspoken)
        assertEquals(1, report.reasons["silent speech"])
        assertEquals(listOf(1000L, 2000L, 5000L, 6000L), report.spokenMs)
    }

    @Test fun shortCueCanUseOnlyTheGapAndLaterStartsStayExact() = inDirectory { dir ->
        val plan = planDub(listOf(SubCue(0, 1.0, 1.18, "needs nearby silence"), SubCue(1, 2.1, 2.2, "next cue")), 3.0)
        val out = File(dir, "borrow.wav")
        val scratch = File(dir, "scratch.wav")
        val report = runBlocking {
            renderDub(plan, out, scratch, { line, file ->
                writePcm16(file, if (line.number == 1) ShortArray(18_000) { 3_000 } else shortArrayOf(9_000))
                SpeechPcmHint.HEADER
            })
        }
        val result = readSpeechWav(out).samples
        assertEquals(1, report.fittedInGap)
        assertTrue(report.skipped.isEmpty())
        assertEquals(0, result[23_999].toInt())
        assertEquals(3_000, result[24_000].toInt())
        assertEquals(3_000, result[41_999].toInt())
        assertEquals(0, result[42_000].toInt())
        assertEquals(9_000, result[50_400].toInt())
    }

    @Test fun naturalPacingUsesFreeSilenceBeforeSpeedingUpAndKeepsTheNextCueStart() = inDirectory { dir ->
        val plan = planDub(listOf(SubCue(0, 1.0, 1.5, "Voice at its original pace"), SubCue(1, 2.0, 2.2, "Next")), 2.4)
        val out = File(dir, "natural.wav")
        val report = runBlocking {
            renderDub(plan, out, File(dir, "cue.wav"), { line, file ->
                writePcm16(file, if (line.number == 1) ShortArray(18_000) { 3_000 } else shortArrayOf(9_000))
                SpeechPcmHint.AZURE_PCM16
            }, preferNaturalPacing = true)
        }
        val samples = readSpeechWav(out).samples
        assertEquals(1, report.fittedInGap)
        assertTrue(report.skipped.isEmpty())
        assertEquals(0, samples[23_999].toInt())
        assertEquals(3_000, samples[24_000].toInt())
        assertEquals(3_000, samples[41_999].toInt())
        assertEquals(0, samples[42_000].toInt())
        assertEquals(0, samples[47_999].toInt())
        assertEquals(9_000, samples[48_000].toInt())
    }

    @Test fun aLineNoEngineCanSpeakIsReportedAndTheRestOfTheDubStillRenders() = inDirectory { dir ->
        val cues = (0..4).map { i -> SubCue(i, i * 1.0, i * 1.0 + .5, "line ${i + 1}") }
        val plan = planDub(cues, 6.0)
        val out = File(dir, "unspoken.wav")
        val rendered = mutableListOf<Int>()
        val report = runBlocking {
            renderDub(plan, out, File(dir, "scratch.wav"), { line, file ->
                rendered += line.number
                if (line.number == 2) throw com.ahcrazy.video2.data.dubbing.SkipDubLine(2, "offline")
                writePcm16(file, shortArrayOf(8_000))
                SpeechPcmHint.HEADER
            })
        }
        assertEquals((1..5).toList(), rendered)
        assertEquals(listOf(2), report.unspoken)
        assertTrue(report.skipped.isEmpty())
        assertEquals(8_000, readSpeechWav(out).samples[plan.lines[2].start.toInt()].toInt())
    }

    @Test fun choosingToSkipDoesNotReRenderEarlierCuesAndKeepsLaterSpeech() = inDirectory { dir ->
        val cues = (0..32).map { i -> SubCue(i, i * .2, i * .2 + .10, "line ${i + 1}") }
        val plan = planDub(cues, 8.0)
        val out = File(dir, "continue.wav")
        val scratch = File(dir, "scratch.wav")
        val asked = mutableListOf<Int>()
        val rendered = mutableListOf<Int>()
        val report = runBlocking {
            renderDub(plan, out, scratch, { line, file ->
                rendered += line.number
                writePcm16(file, if (line.number == 30) ShortArray(DUB_SAMPLE_RATE) { 4_000 } else shortArrayOf(8_000))
                SpeechPcmHint.HEADER
            }, onUnfittable = { line -> asked += line; true })
        }
        assertEquals((1..33).toList(), rendered)
        assertEquals(listOf(30), asked)
        assertEquals(listOf(30), report.skipped)
        assertFalse(scratch.exists())
        val result = readSpeechWav(out).samples
        assertEquals(0, result[plan.lines[29].start.toInt()].toInt())
        assertEquals(8_000, result[plan.lines[30].start.toInt()].toInt())
    }

    @Test fun localPaceCapPrefersReportingAnImpossibleCueOverRushingIt() = inDirectory { dir ->
        val plan = planDub(listOf(SubCue(0, 0.0, .3, "too tight"), SubCue(1, .3, .6, "next")), .7)
        val report = runBlocking {
            renderDub(plan, File(dir, "cap.wav"), File(dir, "scratch.wav"), { line, file ->
                writePcm16(file, if (line.number == 1) ShortArray(12_000) { 4_000 } else shortArrayOf(8_000))
                SpeechPcmHint.HEADER
            }, preferNaturalPacing = true, maxSpeed = 1.35f, onUnfittable = { true })
        }
        assertEquals(listOf(1), report.skipped)
        assertEquals(listOf(300L, 600L), report.spokenMs)
    }

    @Test fun decliningTheSkipStopsAtTheActualCue() = inDirectory { dir ->
        val plan = planDub(listOf(SubCue(0, 0.0, .1, "too tight"), SubCue(1, .11, .2, "later")))
        val scratch = File(dir, "scratch.wav")
        val stopped = assertThrows(DubFailure::class.java) {
            runBlocking {
                renderDub(plan, File(dir, "unused.wav"), scratch, { _, file ->
                    writePcm16(file, ShortArray(DUB_SAMPLE_RATE) { 1_000 })
                    SpeechPcmHint.HEADER
                }, onUnfittable = { false })
            }
        }
        assertEquals(DubIssue.CUE_TOO_LONG, stopped.issue)
        assertEquals(1, stopped.line)
        assertFalse(scratch.exists())
    }

    @Test fun overlappingSpeechIsMixedAtItsOwnStartAndBendsTowardsFullScaleWithoutWrapping() = inDirectory { dir ->
        val out = File(dir, "overlap.wav")
        RandomAccessFile(out, "rw").use { file ->
            TimedDubWav(file, 10).apply {
                add(2, shortArrayOf(100, 20_000, -20_000, 120))
                add(3, shortArrayOf(20_000, -20_000, 1_000, 200))
                add(8, shortArrayOf(700))
                finish()
            }
        }
        assertArrayEquals(shortArrayOf(0, 0, 100, 32_396, -32_396, 1120, 200, 0, 700, 0), readSpeechWav(out).samples)
    }

    @Test fun parsesPaddedMetadataAndStereoWavAndRejectsTruncatedData() = inDirectory { dir ->
        val out = File(dir, "stereo.wav")
        val b = ByteBuffer.allocate(62).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(54).put("WAVEJUNK".toByteArray()).putInt(1).put(3.toByte()).put(0.toByte())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(16_000).putInt(64_000).putShort(4).putShort(16)
        b.put("data".toByteArray()).putInt(8).putShort(600).putShort(1400).putShort(-1100).putShort(100)
        out.writeBytes(b.array())
        val stereo = readSpeechWav(out)
        assertEquals(16_000, stereo.rate)
        assertArrayEquals(shortArrayOf(1000, -500), stereo.samples)
        RandomAccessFile(out, "rw").use { it.setLength(60) }
        assertEquals(DubIssue.AUDIO_FORMAT, assertThrows(DubFailure::class.java) { readSpeechWav(out) }.issue)
    }

    @Test fun readsAndroidFloatOutputEvenWhenTheWavHeaderSaysIntegerPcm() = inDirectory { dir ->
        val out = File(dir, "float.wav")
        val pcm = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
        pcm.put("RIFF".toByteArray()).putInt(48).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(24_000).putInt(96_000).putShort(4).putShort(32)
            .put("data".toByteArray()).putInt(12).putFloat(.5f).putFloat(-1f).putFloat(Float.NaN)
        out.writeBytes(pcm.array())
        assertArrayEquals(shortArrayOf(16_384, -32_767, 0), readSpeechWav(out, SpeechPcmHint.FLOAT32).samples)
    }

    @Test fun resamplesAndSpeedsUpOnlyWhenNeededAndErrorsOnImpossibleCues() {
        fun tone(rate: Int, seconds: Double) = ShortArray((rate * seconds).toInt()) { i ->
            (12000 * sin(2 * PI * 200 * i / rate)).toInt().toShort()
        }
        val wav = SpeechPcm(16_000, tone(16_000, 1.0))
        val normal = fitSpeech(wav, 30_000, 1)
        assertTrue(normal.size in 23_950..24_050)
        val faster = fitSpeech(wav, 16_000, 1)
        assertTrue(faster.size in 15_000..16_000)
        val crossings = faster.indices.drop(1).count { i -> faster[i] >= 0 && faster[i - 1] < 0 }
        assertEquals(200.0, crossings.toDouble() * DUB_SAMPLE_RATE / faster.size, 8.0)
        val tooLong = assertThrows(DubFailure::class.java) { fitSpeech(wav, 5_000, 12) }
        assertEquals(DubIssue.CUE_TOO_LONG, tooLong.issue)
        assertEquals(12, tooLong.line)
    }

    @Test fun previewUsesSavedWordsAndRebasesOnlyTheSample() {
        val plan = planDub(listOf(SubCue(1, 64.5, 65.2, "العيّنة"), SubCue(2, 66.0, 67.0, "وتاني سطر"),
            SubCue(3, 90.0, 92.0, "مش جزء من المعاينة")), 100.0)
        val sample = plan.preview()
        assertEquals(64_500L * 24, sample.originalStart)
        assertEquals(0L, sample.lines.first().start)
        assertEquals(1_500L * 24, sample.lines.last().start)
        assertEquals(2_500L * 24, sample.frames)
        assertEquals(listOf("العيّنة", "وتاني سطر"), sample.lines.map { it.text })
        assertEquals(64_500L * 24, plan.lines.first().start)
        assertEquals(100_000L * 24, plan.frames)
        // a start that is not a number cannot be placed at all
        assertEquals(DubIssue.TIMING, assertThrows(DubFailure::class.java) {
            planDub(listOf(SubCue(0, Double.NaN, .3, "غير صالح")))
        }.issue)
    }

    private fun writePcm16(file: File, samples: ShortArray) {
        RandomAccessFile(file, "rw").use { stream ->
            TimedDubWav(stream, samples.size.toLong()).apply { add(0L, samples); finish() }
        }
    }

    private fun inDirectory(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("kadr-dub-timeline").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }
}
