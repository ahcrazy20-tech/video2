package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.splitBatchPcm
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * Quality gate for cutting a spoken batch back into its lines (the thing that decides how many lines may share one speech request).
 * The speech is synthetic (words of voiced buzz with short pauses inside a line, longer pauses between lines), so the numbers
 * are not those of real voices (measured on real speech: 4 lines 99% accepted, 12 lines 52%); the gate only stops a change to
 * the splitter or to the batch size from quietly making the cuts worse.
 */
class SplitQualityTest {
    private val rate = 24_000

    private fun buzz(ms: Int, hz: Double, rnd: Random) = ShortArray(rate * ms / 1000) { i ->
        val env = minOf(1.0, i / (rate * 0.01), (rate * ms / 1000 - i) / (rate * 0.01))
        (5000 * env * sin(2 * PI * hz * i / rate) * (0.6 + 0.4 * sin(2 * PI * 4.5 * i / rate)) + rnd.nextInt(-80, 80)).toInt().toShort()
    }

    private class Batch(val samples: ShortArray, val truthMs: List<Int>, val weights: List<Int>)

    private fun batch(lines: Int, gapMs: IntRange, rnd: Random): Batch {
        var pcm = ShortArray(0)
        val truth = ArrayList<Int>()
        val weights = ArrayList<Int>()
        repeat(lines) { i ->
            var line = ShortArray(0)
            var spoken = 0
            repeat(rnd.nextInt(3, 9)) { w ->
                if (w > 0) { val pause = rnd.nextInt(25, 90); line += ShortArray(rate * pause / 1000); spoken += pause }
                val ms = rnd.nextInt(140, 420); line += buzz(ms, 120.0 + rnd.nextInt(0, 90), rnd); spoken += ms
            }
            if (i > 0) pcm += ShortArray(rate * rnd.nextInt(gapMs.first, gapMs.last + 1) / 1000)
            pcm += line
            truth += spoken
            weights += (spoken * 14 / 1000.0 * (0.8 + rnd.nextDouble() * 0.4)).toInt().coerceAtLeast(3)
        }
        return Batch(pcm, truth, weights)
    }

    /** Share of batches accepted, and share of the lines in accepted batches that were cut to the wrong length. */
    private fun measure(lines: Int, gapMs: IntRange, trials: Int = 150): Pair<Double, Double> {
        val rnd = Random(7)
        var accepted = 0
        var wrong = 0
        repeat(trials) {
            val b = batch(lines, gapMs, rnd)
            val parts = splitBatchPcm(b.samples, rate, b.weights)
            if (parts != null && parts.size == lines) {
                accepted++
                parts.forEachIndexed { i, p -> if (abs(p.size * 1000 / rate - b.truthMs[i]) > 300) wrong++ }
            }
        }
        return accepted.toDouble() / trials to if (accepted == 0) 1.0 else wrong.toDouble() / (accepted * lines)
    }

    // Measured on this synthetic speech (fixed seed): pairs 100% / 0%, four 100% / 0.7%, six 99% / 0.7%, six with short pauses 99% / 4%,
    // twelve 94% / 0.3%. The gates keep a margin below that, so a real regression fails and normal noise does not.
    @Test fun pairsAreCutAlmostAlwaysAndAlmostAlwaysRight() {
        val (accepted, wrong) = measure(2, 400..900)
        assertTrue("accepted $accepted", accepted >= 0.98)
        assertTrue("wrong $wrong", wrong <= 0.02)
    }

    @Test fun fourLinesStayReliable() {
        val (accepted, wrong) = measure(4, 300..700)
        assertTrue("accepted $accepted", accepted >= 0.97)
        assertTrue("wrong $wrong", wrong <= 0.03)
    }

    @Test fun sixLinesAreTheLimitOfWhatIsAskedInOneRequest() {
        val (accepted, wrong) = measure(6, 300..700)
        assertTrue("accepted $accepted", accepted >= 0.95)
        assertTrue("wrong $wrong", wrong <= 0.03)
        val (shortAccepted, shortWrong) = measure(6, 150..350)
        assertTrue("short pauses accepted $shortAccepted", shortAccepted >= 0.93)
        assertTrue("short pauses wrong $shortWrong", shortWrong <= 0.08)
    }
}
