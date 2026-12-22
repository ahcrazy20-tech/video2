package com.ahcrazy.video2.data.live

import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/**
 * Cuts a live 16 kHz mono stream into short pieces for transcription: at a pause once there is enough speech, or at
 * [maxSamples] at the latest. Pieces that are almost all silence are dropped, so silence costs no requests.
 */
internal class LiveSegmenter(
    private val rate: Int = 16_000,
    private val minSamples: Int = rate * 5 / 2,
    private val maxSamples: Int = rate * 6,
    private val pauseSamples: Int = rate * 2 / 5,
    private val silenceRms: Double = 250.0
) {
    private var samples = ShortArray(maxSamples)
    private var size = 0
    private var quiet = 0
    private var loud = 0

    /** Adds one short frame (about 100 ms) and returns a finished piece, or null. */
    fun push(frame: ShortArray, length: Int): ShortArray? {
        if (length <= 0) return null
        var sum = 0.0
        for (i in 0 until length) sum += frame[i].toDouble() * frame[i]
        val silent = sqrt(sum / length) < silenceRms
        val take = minOf(length, maxSamples - size)
        frame.copyInto(samples, size, 0, take)
        size += take
        if (silent) quiet += take else { quiet = 0; loud += take }
        if (size < maxSamples && !(size >= minSamples && quiet >= pauseSamples)) return null
        val piece = if (loud >= rate * 2 / 5) samples.copyOf(size) else null
        size = 0; quiet = 0; loud = 0
        return piece
    }

    companion object {
        /** A WAV file (16-bit mono) around [pcm]. */
        fun wav(pcm: ShortArray, rate: Int = 16_000): ByteArray {
            val out = ByteArrayOutputStream(44 + pcm.size * 2)
            fun text(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
            fun int(v: Int) = repeat(4) { out.write(v ushr (8 * it) and 0xff) }
            fun short(v: Int) = repeat(2) { out.write(v ushr (8 * it) and 0xff) }
            text("RIFF"); int(36 + pcm.size * 2); text("WAVE")
            text("fmt "); int(16); short(1); short(1); int(rate); int(rate * 2); short(2); short(16)
            text("data"); int(pcm.size * 2)
            pcm.forEach { short(it.toInt()) }
            return out.toByteArray()
        }
    }
}
