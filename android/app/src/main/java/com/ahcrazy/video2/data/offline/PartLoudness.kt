package com.ahcrazy.video2.data.offline

import android.os.CancellationSignal
import java.io.File
import java.io.FileInputStream
import kotlin.math.log10
import kotlin.math.sqrt

/** Loudness in dB of every 10 ms of an audio file (decoded to 16 kHz PCM in [scratch], which is deleted afterwards). */
internal fun partLoudnessDb(audio: File, scratch: File, signal: CancellationSignal): FloatArray {
    try {
        decodeLocalPcm(audio, scratch, signal) { }
        val frameBytes = SAMPLE_RATE / 100 * 2
        val out = ArrayList<Float>(((scratch.length() / frameBytes).toInt() + 1).coerceAtLeast(16))
        val buffer = ByteArray(frameBytes * 500)
        FileInputStream(scratch).use { input ->
            var carry = 0
            while (true) {
                val n = input.read(buffer, carry, buffer.size - carry)
                if (n < 0) break
                val total = carry + n
                var pos = 0
                while (pos + frameBytes <= total) {
                    var sum = 0.0
                    var i = pos
                    while (i < pos + frameBytes) {
                        val v = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort().toInt()
                        sum += v.toDouble() * v
                        i += 2
                    }
                    out += (20 * log10(sqrt(sum / (frameBytes / 2)) + 1.0)).toFloat()
                    pos += frameBytes
                }
                carry = total - pos
                System.arraycopy(buffer, pos, buffer, 0, carry)
            }
        }
        return out.toFloatArray()
    } finally {
        scratch.delete()
    }
}
