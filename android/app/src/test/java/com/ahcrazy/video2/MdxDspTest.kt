package com.ahcrazy.video2

import com.ahcrazy.video2.data.separation.Mdx
import com.ahcrazy.video2.data.separation.MdxStft
import com.ahcrazy.video2.data.separation.MixedRadixFft
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class MdxDspTest {
    private fun naive(re: DoubleArray, im: DoubleArray, k: Int): Pair<Double, Double> {
        var sr = 0.0; var si = 0.0
        for (j in re.indices) {
            val a = -2 * PI * ((j.toLong() * k) % re.size) / re.size
            sr += re[j] * cos(a) - im[j] * sin(a); si += re[j] * sin(a) + im[j] * cos(a)
        }
        return sr to si
    }

    @Test fun fftMatchesTheDefinitionForMixedAndPrimeLengths() {
        for (n in listOf(1, 2, 7, 12, 60, 97, 480)) {
            val re = DoubleArray(n) { sin(0.7 * it) + 0.3 * it % 5 }
            val im = DoubleArray(n) { cos(1.3 * it) }
            val expected = (0 until n).map { naive(re, im, it) }
            val fft = MixedRadixFft(n)
            val r = re.copyOf(); val i = im.copyOf()
            fft.forward(r, i)
            for (k in 0 until n) {
                assertEquals("n=$n re[$k]", expected[k].first, r[k], 1e-7 * n)
                assertEquals("n=$n im[$k]", expected[k].second, i[k], 1e-7 * n)
            }
            fft.inverse(r, i)
            for (k in 0 until n) { assertEquals(re[k], r[k], 1e-9 * n); assertEquals(im[k], i[k], 1e-9 * n) }
        }
    }

    @Test fun theModelLengthFftMatchesTheDefinitionOnSomeBins() {
        val n = Mdx.N_FFT
        val re = DoubleArray(n) { sin(0.01 * it) + 0.5 * cos(0.0013 * it) }
        val im = DoubleArray(n)
        val expected = listOf(0, 1, 100, 2000, 3071, 3840, 5000).map { naive(re, im, it) }
        val r = re.copyOf(); val i = im.copyOf()
        MixedRadixFft(n).forward(r, i)
        listOf(0, 1, 100, 2000, 3071, 3840, 5000).forEachIndexed { idx, k ->
            assertEquals("re[$k]", expected[idx].first, r[k], 1e-6)
            assertEquals("im[$k]", expected[idx].second, i[k], 1e-6)
        }
    }

    private fun signal() = FloatArray(Mdx.CHUNK) { i ->
        (sin(0.01 * i) + 0.5 * cos(0.0003 * i.toDouble() * i / 100.0)).toFloat()
    }

    @Test fun stftMatchesTorchOnTheLeftChannel() {
        // Reference values from numpy (center=True, periodic Hann, reflect padding), same signal on both channels.
        val x = signal()
        val out = FloatArray(Mdx.TENSOR_SIZE)
        MdxStft().forward(x, x, out)
        fun at(ch: Int, bin: Int, frame: Int) = out[(ch * Mdx.DIM_F + bin) * Mdx.DIM_T + frame].toDouble()
        val ref = listOf(
            Triple(3 to 1, 45.67406786143965, -19.89539363246258),
            Triple(3 to 100, -0.2908162498220207, 0.018229249056606993),
            Triple(255 to 100, -2.46832837982317, -0.20234464243612552),
            Triple(255 to 2000, 0.13851627500111482, -2.1133558688538194),
            Triple(255 to 3071, -0.15031170889655615, 0.10939598835170944),
        )
        for ((pos, re, im) in ref) {
            val (frame, bin) = pos
            assertEquals("L.re f$frame b$bin", re, at(0, bin, frame), 2e-3)
            assertEquals("L.im f$frame b$bin", im, at(1, bin, frame), 2e-3)
            assertEquals("R.re f$frame b$bin", re, at(2, bin, frame), 2e-3)
            assertEquals("R.im f$frame b$bin", im, at(3, bin, frame), 2e-3)
        }
    }

    @Test fun resamplerKeepsDurationAndContent() {
        val resampler = com.ahcrazy.video2.data.separation.StereoResampler(44_100)
        resampler.setInputRate(48_000)
        val out = ArrayList<Float>()
        for (i in 0 until 48_000) {
            val v = sin(2 * PI * 440 * i / 48_000.0).toFloat()
            resampler.push(v, v) { l, _ -> out += l }
        }
        assertEquals(44_100.0, out.size.toDouble(), 3.0)
        // The 440 Hz tone is still there: sample 1000 of the output sits at t = 1000 / 44100 s.
        assertEquals(sin(2 * PI * 440 * 1000 / 44_100.0), out[1000].toDouble(), 0.01)
    }

    @Test fun inverseUndoesTheForwardTransformForABandLimitedSignal() {
        val left = signal()
        val right = FloatArray(Mdx.CHUNK) { (0.5 * sin(0.02 * it)).toFloat() }
        val spec = FloatArray(Mdx.TENSOR_SIZE)
        val stft = MdxStft()
        stft.forward(left, right, spec)
        val outL = FloatArray(Mdx.CHUNK); val outR = FloatArray(Mdx.CHUNK)
        stft.inverse(spec, outL, outR)
        var worst = 0.0
        // The first and last window edges rely on reflect padding; compare the part the separator keeps.
        for (i in Mdx.TRIM until Mdx.CHUNK - Mdx.TRIM) {
            worst = maxOf(worst, abs((outL[i] - left[i]).toDouble()), abs((outR[i] - right[i]).toDouble()))
        }
        assertEquals(0.0, worst, 2e-3)
    }
}
