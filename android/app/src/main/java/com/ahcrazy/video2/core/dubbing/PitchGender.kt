package com.ahcrazy.video2.core.dubbing

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A local check of a speaker's male/female casting from the voice itself: the pitch of speech (fundamental frequency).
 * Adult male voices sit mostly below ~165 Hz and female voices above ~180 Hz; the band between is left to the model.
 * When the measured pitch of a whole speaker clearly disagrees with the cast, the measurement wins.
 */
internal object PitchGender {
    const val MALE_BELOW_HZ = 165.0
    const val FEMALE_ABOVE_HZ = 180.0
    const val RATE = 16_000
    private const val MIN_HZ = 70
    private const val MAX_HZ = 400
    private const val MIN_VOICED_FRAMES = 8
    private const val MIN_CUES = 2
    private const val CUES_PER_SPEAKER = 8
    private const val MAX_CUE_SECONDS = 8

    fun registerOf(hz: Double): GeminiRegister? = when {
        hz < MALE_BELOW_HZ -> GeminiRegister.MASCULINE
        hz > FEMALE_ABOVE_HZ -> GeminiRegister.FEMININE
        else -> null
    }

    /** Median pitch in Hz of the voiced frames of 16 kHz mono speech, or null if there is too little voiced speech. */
    fun medianPitchHz(pcm: ShortArray): Double? {
        // Half rate (8 kHz) is plenty for 70-400 Hz and four times cheaper.
        val half = ShortArray(pcm.size / 2) { ((pcm[2 * it] + pcm[2 * it + 1]) / 2).toShort() }
        val rate = RATE / 2
        val frame = rate * 40 / 1000
        val hop = rate * 20 / 1000
        if (half.size < frame * 2) return null
        val minLag = rate / MAX_HZ
        val maxLag = rate / MIN_HZ
        val rms = ArrayList<Double>()
        var s = 0
        while (s + frame + maxLag <= half.size) {
            var e = 0.0
            for (i in 0 until frame) { val v = half[s + i].toDouble(); e += v * v }
            rms += sqrt(e / frame); s += hop
        }
        if (rms.isEmpty()) return null
        val loud = rms.max() * 0.3
        val pitches = ArrayList<Double>()
        for ((n, level) in rms.withIndex()) {
            if (level < loud || level < 200.0) continue
            val start = n * hop
            val r0 = autocorrelation(half, start, frame, 0)
            if (r0 <= 0.0) continue
            val corr = DoubleArray(maxLag + 1) { if (it < minLag) 0.0 else autocorrelation(half, start, frame, it) / r0 }
            var top = minLag
            for (lag in minLag..maxLag) if (corr[lag] > corr[top]) top = lag
            if (corr[top] < 0.5) continue
            // The first strong peak is the pitch period; later peaks at 2x, 3x... are the same period again (and a
            // fractional period can make one of those slightly stronger), so a multiple must not win.
            var best = top
            for (lag in minLag + 1 until maxLag) {
                if (corr[lag] >= corr[lag - 1] && corr[lag] >= corr[lag + 1] && corr[lag] >= corr[top] * 0.8) { best = lag; break }
            }
            pitches += rate.toDouble() / best
        }
        if (pitches.size < MIN_VOICED_FRAMES) return null
        pitches.sort()
        return pitches[pitches.size / 2]
    }

    private fun autocorrelation(x: ShortArray, start: Int, length: Int, lag: Int): Double {
        var sum = 0.0
        for (i in 0 until length) sum += x[start + i].toDouble() * x[start + i + lag]
        return sum
    }

    /**
     * Median pitch per speaker over their longest clearly-attributed lines. [read] returns the 16 kHz samples
     * of [from, from + count) (clamped to the file). Speakers without enough voiced speech are left out.
     */
    fun speakerPitches(direction: GeminiDirection, plan: DubPlan, read: (from: Long, count: Int) -> ShortArray): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        for (character in direction.cast) {
            val lines = plan.lines.filter { line ->
                val m = direction.matches[line.number]
                m != null && m.speaker == character.id && !m.uncertain && !m.estimated && line.end > line.start
            }.sortedByDescending { it.end - it.start }.take(CUES_PER_SPEAKER)
            val perCue = lines.mapNotNull { line ->
                val from = line.start * RATE / DUB_SAMPLE_RATE
                val count = ((line.end - line.start) * RATE / DUB_SAMPLE_RATE).toInt().coerceAtMost(MAX_CUE_SECONDS * RATE)
                if (count < RATE) null else medianPitchHz(read(from, count))
            }
            if (perCue.size >= MIN_CUES) out[character.id] = perCue.sorted()[perCue.size / 2]
        }
        return out
    }

    /**
     * Re-casts a speaker whose measured pitch clearly says the other gender (or says one where the model was unsure).
     * A voice the user picked by hand is never touched. Returns the new direction and the ids that were changed.
     */
    fun reconcile(direction: GeminiDirection, pitches: Map<Int, Double>): Pair<GeminiDirection, List<Int>> {
        val changed = mutableListOf<Int>()
        val used = direction.cast.map { it.preset.name }.toMutableSet()
        val cast = direction.cast.map { c ->
            val measured = pitches[c.id]?.let(::registerOf)
            // A child's voice is high whoever the child is, so its pitch says nothing about boy or girl: the model's choice stays.
            if (measured == null || c.overridden || c.trait == GeminiTrait.CHILDLIKE || measured == c.preset.register) return@map c
            val voice = geminiPresets.filter { it.register == measured }.let { pool -> pool.firstOrNull { it.name !in used } ?: pool.first() }
            used += voice.name
            changed += c.id
            c.copy(register = measured, preset = voice)
        }
        return direction.copy(cast = cast) to changed
    }
}

/** Reads a 16 kHz mono 16-bit little-endian PCM range as samples (clamped to what the file holds). */
internal fun readPcm16(file: java.io.File, from: Long, count: Int): ShortArray = java.io.RandomAccessFile(file, "r").use { f ->
    val total = f.length() / 2
    if (from < 0 || from >= total) return ShortArray(0)
    val n = minOf(count.toLong(), total - from).toInt()
    val bytes = ByteArray(n * 2)
    f.seek(from * 2); f.readFully(bytes)
    ShortArray(n) { ((bytes[2 * it + 1].toInt() shl 8) or (bytes[2 * it].toInt() and 0xff)).toShort() }
}
