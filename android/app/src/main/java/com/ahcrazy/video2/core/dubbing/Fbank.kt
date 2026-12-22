package com.ahcrazy.video2.core.dubbing

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Kaldi-style log mel filterbank features of 16 kHz speech (80 bands, 25 ms frames every 10 ms, Hamming window, pre-emphasis,
 * per-clip mean removal): the input the speaker model expects. Pure Kotlin, checked against a Python reference in the tests.
 */
internal object Fbank {
    const val RATE = 16_000
    const val FRAME = 400
    const val SHIFT = 160
    const val NFFT = 512
    const val MELS = 80
    private const val BINS = NFFT / 2
    private const val FLOOR = 1.1920929e-07

    private val window = DoubleArray(FRAME) { 0.54 - 0.46 * cos(2.0 * PI * it / (FRAME - 1)) }
    private val cosT = DoubleArray(NFFT / 2) { cos(2.0 * PI * it / NFFT) }
    private val sinT = DoubleArray(NFFT / 2) { -sin(2.0 * PI * it / NFFT) }

    private fun mel(hz: Double) = 1127.0 * ln(1.0 + hz / 700.0)
    private fun inverseMel(m: Double) = 700.0 * (exp(m / 1127.0) - 1.0)

    private val banks: Array<DoubleArray> by lazy {
        val low = mel(20.0); val high = mel(8000.0)
        val delta = (high - low) / (MELS + 1)
        Array(MELS) { b ->
            val l = low + b * delta; val c = low + (b + 1) * delta; val r = low + (b + 2) * delta
            DoubleArray(BINS) { i ->
                val m = mel(i * RATE.toDouble() / NFFT)
                if (m > l && m < r) (if (m <= c) (m - l) / (c - l) else (r - m) / (r - c)) else 0.0
            }
        }
    }

    /** Power spectrum bins 0 until 256 of a real frame zero-padded to 512 points (iterative radix-2 FFT). */
    private fun power(frame: DoubleArray, re: DoubleArray, im: DoubleArray, out: DoubleArray) {
        java.util.Arrays.fill(re, 0.0); java.util.Arrays.fill(im, 0.0)
        // Bit-reversed copy.
        for (i in 0 until FRAME) re[bitReverse(i)] = frame[i]
        var size = 2
        while (size <= NFFT) {
            val half = size / 2; val step = NFFT / size
            var start = 0
            while (start < NFFT) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]; val wi = sinT[k * step]
                    val a = start + k; val b = a + half
                    val tr = re[b] * wr - im[b] * wi; val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                }
                start += size
            }
            size *= 2
        }
        for (i in 0 until BINS) out[i] = re[i] * re[i] + im[i] * im[i]
    }

    private val reversed = IntArray(NFFT) { i ->
        var x = i; var r = 0
        repeat(9) { r = (r shl 1) or (x and 1); x = x shr 1 }
        r
    }
    private fun bitReverse(i: Int) = reversed[i]

    /** Features of [count] samples of [pcm] from [from], one row per frame; empty when shorter than one frame. */
    fun compute(pcm: ShortArray, from: Int = 0, count: Int = pcm.size - from): Array<FloatArray> {
        val frames = if (count < FRAME) 0 else 1 + (count - FRAME) / SHIFT
        if (frames <= 0) return emptyArray()
        val rows = Array(frames) { FloatArray(MELS) }
        val frame = DoubleArray(FRAME); val re = DoubleArray(NFFT); val im = DoubleArray(NFFT); val spectrum = DoubleArray(BINS)
        for (f in 0 until frames) {
            val base = from + f * SHIFT
            var mean = 0.0
            for (i in 0 until FRAME) { frame[i] = pcm[base + i].toDouble(); mean += frame[i] }
            mean /= FRAME
            for (i in 0 until FRAME) frame[i] -= mean
            // Pre-emphasis, written backwards so each sample still sees the one before it unchanged.
            for (i in FRAME - 1 downTo 1) frame[i] -= 0.97 * frame[i - 1]
            frame[0] -= 0.97 * frame[0]
            for (i in 0 until FRAME) frame[i] *= window[i]
            power(frame, re, im, spectrum)
            for (m in 0 until MELS) {
                var e = 0.0
                val w = banks[m]
                for (i in 0 until BINS) e += w[i] * spectrum[i]
                rows[f][m] = ln(max(e, FLOOR)).toFloat()
            }
        }
        for (m in 0 until MELS) {
            var mean = 0.0
            for (f in 0 until frames) mean += rows[f][m]
            mean /= frames
            for (f in 0 until frames) rows[f][m] = (rows[f][m] - mean).toFloat()
        }
        return rows
    }
}
