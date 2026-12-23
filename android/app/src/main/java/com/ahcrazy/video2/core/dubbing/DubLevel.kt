package com.ahcrazy.video2.core.dubbing

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Every stock voice (and every engine) comes out at its own loudness, so one dub could have a booming man and a quiet woman
 * before any acting effect is added. [apply] brings each spoken line to the same speech level (measured on the voiced
 * stretches only, never raising noise), within +-9 dB and never past the peak ceiling. [softSum] mixes two lines that overlap
 * without the harsh clipping a plain addition gives.
 */
internal object DubLevel {
    const val TARGET_RMS = 0.085f          // about -21 dBFS of speech
    const val MAX_CHANGE_DB = 9f
    const val PEAK_CEILING = 0.95f
    private const val FRAME = 320           // 20 ms at 16 kHz (the dub itself runs at 24 kHz: the frame is then 13 ms, which the level measure does not mind)
    private const val GATE = 0.012f         // frames quieter than this are pauses, not speech
    private const val MIN_ACTIVE_FRAMES = 6

    /** RMS of the voiced frames (0 when there are fewer than a few of them) and the highest peak, both as 0..1 fractions. */
    fun measure(pcm: ShortArray): Pair<Float, Float> {
        var energy = 0.0
        var active = 0L
        var frames = 0
        var peak = 0f
        var i = 0
        while (i < pcm.size) {
            val end = minOf(pcm.size, i + FRAME)
            var sum = 0.0
            for (j in i until end) {
                val v = pcm[j] / 32768f
                sum += v * v
                if (abs(v) > peak) peak = abs(v)
            }
            val rms = sqrt(sum / (end - i)).toFloat()
            if (rms >= GATE) { energy += sum; active += (end - i); frames++ }
            i = end
        }
        return (if (frames < MIN_ACTIVE_FRAMES) 0f else sqrt(energy / active).toFloat()) to peak
    }

    /** The gain to apply to [pcm] (1 = leave it), or 1 when it is too short or too close to the target to matter. */
    fun gainFor(pcm: ShortArray): Float {
        val (rms, peak) = measure(pcm)
        if (rms <= 0f || peak <= 0f) return 1f
        val wantedDb = (20 * log10(TARGET_RMS / rms)).coerceIn(-MAX_CHANGE_DB, MAX_CHANGE_DB)
        var gain = 10f.pow(wantedDb / 20f)
        gain = minOf(gain, PEAK_CEILING / peak)
        return if (abs(20 * log10(gain)) < 0.5f) 1f else gain
    }

    fun apply(pcm: ShortArray): ShortArray {
        val gain = gainFor(pcm)
        if (gain == 1f) return pcm
        return ShortArray(pcm.size) { (pcm[it] * gain).toInt().coerceIn(-32768, 32767).toShort() }
    }

    private const val KNEE = 24_576
    /** Adds two samples; above the knee the sum bends smoothly towards full scale instead of cutting flat. */
    fun softSum(a: Int, b: Int): Int {
        val s = a + b
        val m = abs(s)
        if (m <= KNEE) return s
        val bent = KNEE + ((32_767 - KNEE) * tanh((m - KNEE) / (32_767.0 - KNEE))).toInt()
        return if (s < 0) -bent else bent
    }
}
