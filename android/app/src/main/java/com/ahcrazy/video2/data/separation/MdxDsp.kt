package com.ahcrazy.video2.data.separation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Parameters of the UVR MDX-Net "Kim_Vocal_2" model: input and output are [1, 4, DIM_F, DIM_T] spectrogram tensors. */
internal object Mdx {
    const val SAMPLE_RATE = 44_100
    const val N_FFT = 7_680
    const val HOP = 1_024
    const val DIM_F = 3_072
    const val DIM_T = 256
    /** Samples per model window: DIM_T frames with center padding. */
    const val CHUNK = HOP * (DIM_T - 1)
    /** Edge samples of each window that are discarded (their spectra lack context). */
    const val TRIM = N_FFT / 2
    /** Samples a window contributes to the output. */
    const val GEN = CHUNK - 2 * TRIM
    const val TENSOR_SIZE = 4 * DIM_F * DIM_T
}

/**
 * In-place complex FFT of any length, as a mixed-radix Cooley-Tukey over the prime factors of [n] (7680 = 2^9 * 3 * 5, so
 * nothing needs padding to a power of two). Doubles throughout. Not thread safe: it keeps scratch buffers.
 */
internal class MixedRadixFft(val n: Int) {
    private val factors: IntArray
    private val cosT = DoubleArray(n)
    private val sinT = DoubleArray(n)   // W_n^k = cos + i*sin with sin = -sin(2*pi*k/n)
    private val tmpRe = DoubleArray(n)
    private val tmpIm = DoubleArray(n)
    private val scratchRe: Array<DoubleArray>
    private val scratchIm: Array<DoubleArray>

    init {
        require(n >= 1)
        val list = mutableListOf<Int>()
        var rest = n
        var p = 2
        while (rest > 1) {
            while (rest % p == 0) { list += p; rest /= p }
            p += if (p == 2) 1 else 2
            if (p * p > rest && rest > 1) { list += rest; rest = 1 }
        }
        factors = list.toIntArray()
        for (k in 0 until n) {
            val a = -2.0 * PI * k / n
            cosT[k] = cos(a); sinT[k] = sin(a)
        }
        scratchRe = Array(factors.size) { DoubleArray(factors[it]) }
        scratchIm = Array(factors.size) { DoubleArray(factors[it]) }
    }

    /** Forward DFT (negative exponent), unscaled. */
    fun forward(re: DoubleArray, im: DoubleArray) {
        rec(re, im, 0, 1, tmpRe, tmpIm, 0, n, 0)
        System.arraycopy(tmpRe, 0, re, 0, n); System.arraycopy(tmpIm, 0, im, 0, n)
    }

    /** Inverse DFT including the 1/n scale: conj(F(conj(x))) / n. */
    fun inverse(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until n) im[i] = -im[i]
        forward(re, im)
        val s = 1.0 / n
        for (i in 0 until n) { re[i] *= s; im[i] = -im[i] * s }
    }

    private fun rec(inR: DoubleArray, inI: DoubleArray, inOff: Int, stride: Int,
                    outR: DoubleArray, outI: DoubleArray, outOff: Int, size: Int, fi: Int) {
        if (size == 1) { outR[outOff] = inR[inOff]; outI[outOff] = inI[inOff]; return }
        val r = factors[fi]
        val m = size / r
        for (q in 0 until r) rec(inR, inI, inOff + q * stride, stride * r, outR, outI, outOff + q * m, m, fi + 1)
        val tw = n / size
        if (r == 2) {
            for (k in 0 until m) {
                val idx = k * tw
                val c = cosT[idx]; val s = sinT[idx]
                val a = outOff + k; val b = a + m
                val yr = outR[b] * c - outI[b] * s
                val yi = outR[b] * s + outI[b] * c
                val xr = outR[a]; val xi = outI[a]
                outR[a] = xr + yr; outI[a] = xi + yi
                outR[b] = xr - yr; outI[b] = xi - yi
            }
            return
        }
        val tr = scratchRe[fi]; val ti = scratchIm[fi]
        val rStep = n / r
        for (k in 0 until m) {
            for (q in 0 until r) {
                val idx = q * k * tw
                val c = cosT[idx]; val s = sinT[idx]
                val yr = outR[outOff + q * m + k]; val yi = outI[outOff + q * m + k]
                tr[q] = yr * c - yi * s; ti[q] = yr * s + yi * c
            }
            for (p in 0 until r) {
                var sr = 0.0; var si = 0.0
                for (q in 0 until r) {
                    val idx = ((q * p) % r) * rStep
                    val c = cosT[idx]; val s = sinT[idx]
                    sr += tr[q] * c - ti[q] * s; si += tr[q] * s + ti[q] * c
                }
                outR[outOff + p * m + k] = sr; outI[outOff + p * m + k] = si
            }
        }
    }
}

/**
 * The STFT / inverse STFT the MDX-Net model expects, matching torch.stft(center=True, periodic Hann window, reflect padding)
 * for a stereo window of [Mdx.CHUNK] samples. Two real channels share one complex FFT (left in the real part, right in
 * the imaginary part). Tensor layout: channel (L.re, L.im, R.re, R.im), then frequency, then time.
 */
internal class MdxStft {
    private val fft = MixedRadixFft(Mdx.N_FFT)
    private val window = DoubleArray(Mdx.N_FFT) { 0.5 - 0.5 * cos(2.0 * PI * it / Mdx.N_FFT) }
    private val re = DoubleArray(Mdx.N_FFT)
    private val im = DoubleArray(Mdx.N_FFT)
    private val accL = DoubleArray(Mdx.CHUNK)
    private val accR = DoubleArray(Mdx.CHUNK)
    /** 1 / (sum of squared windows covering each sample): the overlap-add normalisation of the inverse transform. */
    private val norm = DoubleArray(Mdx.CHUNK).also { acc ->
        for (t in 0 until Mdx.DIM_T) {
            val start = t * Mdx.HOP - Mdx.N_FFT / 2
            for (j in 0 until Mdx.N_FFT) {
                val pos = start + j
                if (pos in 0 until Mdx.CHUNK) acc[pos] += window[j] * window[j]
            }
        }
        for (i in acc.indices) acc[i] = 1.0 / max(acc[i], 1e-11)
    }

    private fun reflect(pos: Int): Int {
        val last = Mdx.CHUNK - 1
        var p = pos
        if (p < 0) p = -p
        if (p > last) p = 2 * last - p
        return p
    }

    /** [left] and [right] hold Mdx.CHUNK samples each; [out] receives Mdx.TENSOR_SIZE floats. */
    fun forward(left: FloatArray, right: FloatArray, out: FloatArray) {
        require(left.size >= Mdx.CHUNK && right.size >= Mdx.CHUNK && out.size >= Mdx.TENSOR_SIZE)
        val plane = Mdx.DIM_F * Mdx.DIM_T
        for (t in 0 until Mdx.DIM_T) {
            val start = t * Mdx.HOP - Mdx.N_FFT / 2
            for (j in 0 until Mdx.N_FFT) {
                val idx = reflect(start + j)
                re[j] = left[idx] * window[j]; im[j] = right[idx] * window[j]
            }
            fft.forward(re, im)
            for (k in 0 until Mdx.DIM_F) {
                val nk = if (k == 0) 0 else Mdx.N_FFT - k
                val o = k * Mdx.DIM_T + t
                out[o] = ((re[k] + re[nk]) / 2).toFloat()                 // L.re
                out[plane + o] = ((im[k] - im[nk]) / 2).toFloat()         // L.im
                out[2 * plane + o] = ((im[k] + im[nk]) / 2).toFloat()     // R.re
                out[3 * plane + o] = (-(re[k] - re[nk]) / 2).toFloat()    // R.im
            }
        }
    }

    /** Turns a model output tensor back into [Mdx.CHUNK] samples per channel. */
    fun inverse(spec: FloatArray, outLeft: FloatArray, outRight: FloatArray) {
        require(spec.size >= Mdx.TENSOR_SIZE && outLeft.size >= Mdx.CHUNK && outRight.size >= Mdx.CHUNK)
        val plane = Mdx.DIM_F * Mdx.DIM_T
        accL.fill(0.0); accR.fill(0.0)
        for (t in 0 until Mdx.DIM_T) {
            re.fill(0.0); im.fill(0.0)
            for (k in 0 until Mdx.DIM_F) {
                val o = k * Mdx.DIM_T + t
                val lr = spec[o].toDouble(); val li = spec[plane + o].toDouble()
                val rr = spec[2 * plane + o].toDouble(); val ri = spec[3 * plane + o].toDouble()
                // Z = X_L + i*X_R for the positive bins; the negative bins come from the conjugate symmetry of each channel.
                re[k] = lr - ri; im[k] = li + rr
                if (k > 0) { val nk = Mdx.N_FFT - k; re[nk] = lr + ri; im[nk] = -li + rr }
            }
            fft.inverse(re, im)
            val start = t * Mdx.HOP - Mdx.N_FFT / 2
            for (j in 0 until Mdx.N_FFT) {
                val pos = start + j
                if (pos in 0 until Mdx.CHUNK) { accL[pos] += re[j] * window[j]; accR[pos] += im[j] * window[j] }
            }
        }
        for (i in 0 until Mdx.CHUNK) { outLeft[i] = (accL[i] * norm[i]).toFloat(); outRight[i] = (accR[i] * norm[i]).toFloat() }
    }
}
