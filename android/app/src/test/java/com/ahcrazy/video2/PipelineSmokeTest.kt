package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.CinematicFx
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.OriginalFeatures
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.TimedDubWav
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import com.ahcrazy.video2.core.net.TranslationCache
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.data.dubbing.renderDub
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.sin

/**
 * A short fake video through every stage that does not need the network: transcript (SRT) -> translation (with the cache) ->
 * subtitle export -> dub plan -> cinematic analysis -> render -> exported dub audio. It runs in every CI build, so a stage that
 * breaks is caught before an APK is produced.
 */
class PipelineSmokeTest {
    private val transcript = """
        1
        00:00:01,000 --> 00:00:03,000
        Hello there, how are you?

        2
        00:00:03,500 --> 00:00:05,500
        I am fine,
        thank you.

        3
        00:00:05,000 --> 00:00:06,500
        (both talking at once)

        4
        00:00:08,000 --> 00:00:10,000
        See you tomorrow.
    """.trimIndent()

    private fun tone(frames: Int, amp: Int) = ShortArray(frames) { (sin(it * 0.06) * amp).toInt().toShort() }

    @Test fun transcriptToTranslationToDubbedAudio() {
        val dir = Files.createTempDirectory("kadr-pipeline").toFile()
        try {
            // 1. transcript
            val cues = SrtCodec.parse(transcript)
            assertEquals(4, cues.size)
            // 2. translation through the cache: the second pass must not call the translator
            val cache = TranslationCache(File(dir, "cache"))
            var calls = 0
            fun translate(): List<String> {
                val key = TranslationCache.key("en", "ar", "sys", cues.map { it.original })
                return cache.get(key, cues.size) ?: run { calls++; cues.map { "ترجمة ${it.index + 1}\nسطر تاني" }.also { cache.put(key, it) } }
            }
            val first = translate(); val second = translate()
            assertEquals(first, second); assertEquals(1, calls)
            cues.forEachIndexed { i, c -> c.translated = first[i] }
            // 3. subtitle exports
            val bilingual = SrtCodec.parse(SrtCodec.write(cues, "bilingual"))
            assertEquals(4, bilingual.size)
            assertTrue(bilingual[1].original.contains("I am fine") && bilingual[1].original.contains("ترجمة 2"))
            val arabicOnly = SrtCodec.parse(SrtCodec.write(cues, "translated"))
            assertTrue(arabicOnly.all { it.original.startsWith("ترجمة") })
            // 4. plan from the translated cues (overlapping lines 2 and 3 are kept)
            val plan = planDub(arabicOnly, 12.0)
            assertEquals(4, plan.lines.size)
            assertTrue(plan.lines[2].start < plan.lines[1].end)
            // 5. cinematic analysis from synthetic original features, then render with a fake voice
            val n = 1200
            val rms = FloatArray(n) { 0.0008f }
            plan.lines.forEach { l -> for (f in (l.start * 1000 / DUB_SAMPLE_RATE / 10).toInt()..(l.end * 1000 / DUB_SAMPLE_RATE / 10).toInt()) if (f < n) rms[f] = 0.06f }
            val fx = CinematicFx.analyse(OriginalFeatures(rms, FloatArray(n) { rms[it] * 0.4f }), plan)
            val out = File(dir, "dub.wav")
            val report = runBlocking {
                renderDub(plan, out, File(dir, "scratch.wav"), { line, file ->
                    val frames = (DUB_SAMPLE_RATE * 0.6).toInt() + line.text.length * 300
                    RandomAccessFile(file, "rw").use { s -> TimedDubWav(s, frames.toLong()).apply { add(0L, tone(frames, 9000)); finish() } }
                    SpeechPcmHint.HEADER
                }, cinematic = fx)
            }
            assertTrue(report.skipped.isEmpty() && report.unspoken.isEmpty())
            // 6. the exported dub audio: right length, speech inside every cue, silence in the long gap, nothing clipped
            val pcm = readSpeechWav(out).samples
            assertEquals(12L * DUB_SAMPLE_RATE, pcm.size.toLong())
            plan.lines.forEach { l ->
                val from = l.start.toInt(); val to = minOf(l.end.toInt(), pcm.size)
                assertTrue("line ${l.number} is silent", (from until to).any { abs(pcm[it].toInt()) > 500 })
            }
            val gap = (6.9 * DUB_SAMPLE_RATE).toInt()..(7.9 * DUB_SAMPLE_RATE).toInt()
            assertTrue("gap should be quiet", gap.all { abs(pcm[it].toInt()) < 3000 })
            assertTrue(pcm.all { abs(it.toInt()) <= 32767 * 0.97 + 20000 })
        } finally { dir.deleteRecursively() }
    }
}
