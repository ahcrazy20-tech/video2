package com.ahcrazy.video2.core.dubbing

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** Mono 16-bit PCM read from a WAV held in memory (as returned by a speech request). */
internal class BatchPcm(val rate: Int, val samples: ShortArray)

/** Reads a canonical mono 16-bit PCM WAV from [wav], or null when it is anything else. */
internal fun readBatchWav(wav: ByteArray): BatchPcm? {
    if (wav.size < 46 || String(wav, 0, 4, Charsets.US_ASCII) != "RIFF" || String(wav, 8, 4, Charsets.US_ASCII) != "WAVE") return null
    val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
    var at = 12
    var rate = 0; var ok = false
    while (at + 8 <= wav.size) {
        val tag = String(wav, at, 4, Charsets.US_ASCII)
        val size = buf.getInt(at + 4).toLong() and 0xffffffffL
        val body = at + 8
        if (tag == "fmt " && size >= 16 && body + 16 <= wav.size) {
            val encoding = buf.getShort(body).toInt(); val channels = buf.getShort(body + 2).toInt()
            rate = buf.getInt(body + 4); val bits = buf.getShort(body + 14).toInt()
            ok = encoding == 1 && channels == 1 && bits == 16 && rate in 8_000..96_000
        } else if (tag == "data") {
            if (!ok) return null
            val bytes = minOf(size, (wav.size - body).toLong()).toInt() and 1.inv()
            if (bytes < 2) return null
            val samples = ShortArray(bytes / 2)
            buf.position(body); buf.asShortBuffer().get(samples)
            return BatchPcm(rate, samples)
        }
        at = body + size.toInt() + (size.toInt() and 1)
        if (at < 0) return null
    }
    return null
}

internal fun pcmToWav(rate: Int, samples: ShortArray): ByteArray {
    val header = monoPcm16Header(rate, samples.size * 2L)
    val out = ByteBuffer.allocate(header.size + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    out.put(header); samples.forEach { out.putShort(it) }
    return out.array()
}

private const val FRAME_MS = 10
private const val MIN_GAP_FRAMES = 8          // 80 ms of quiet counts as a possible boundary
private const val MIN_PART_MS = 250
private const val MAX_BOUNDARY_SHIFT = 0.22   // a boundary may sit this far (of the whole speech) from where the text lengths say
private const val EDGE_PAD_MS = 40

/**
 * Splits one spoken batch (several lines read in a row) back into one clip per line.
 *
 * The cut points are the quiet gaps between the lines. [weights] (about the text length of each line) say where each
 * boundary should roughly fall; among the real gaps the best pairing is chosen, longer gaps winning over short ones.
 * Returns null whenever the result is not trustworthy (too few gaps, a boundary far from where it should be, a part
 * too short or too long for its text, a silent part), so the caller can ask for the lines one by one instead.
 */
internal fun splitBatchPcm(samples: ShortArray, rate: Int, weights: List<Int>): List<ShortArray>? {
    val n = weights.size
    if (n == 0 || weights.any { it <= 0 }) return null
    val frame = rate * FRAME_MS / 1000
    val frames = samples.size / frame
    if (frames < 10) return null
    val rms = DoubleArray(frames) { f ->
        var sum = 0.0
        for (i in f * frame until (f + 1) * frame) sum += samples[i].toDouble() * samples[i]
        sqrt(sum / frame)
    }
    val loud = rms.filter { it > 1.0 }.sorted()
    if (loud.isEmpty()) return null
    val p90 = loud[(loud.size * 0.9).toInt().coerceAtMost(loud.size - 1)]
    val threshold = maxOf(60.0, 0.05 * p90)
    val quiet = BooleanArray(frames) { rms[it] < threshold }
    val first = quiet.indexOfFirst { !it }
    val last = quiet.indexOfLast { !it }
    if (first < 0) return null
    val total = last + 1 - first
    if (n == 1) return listOf(trimEdges(samples, frame, first, last + 1, rate))

    // Quiet runs strictly inside the speech.
    data class Gap(val start: Int, val len: Int) { val center get() = start + len / 2 }
    val gaps = mutableListOf<Gap>()
    var f = first
    while (f <= last) {
        if (quiet[f]) {
            var e = f
            while (e <= last && quiet[e]) e++
            if (e - f >= MIN_GAP_FRAMES) gaps += Gap(f, e - f)
            f = e
        } else f++
    }
    if (gaps.size < n - 1) return null

    val sumW = weights.sum().toDouble()
    val expected = (1 until n).map { k -> first + total * weights.take(k).sum() / sumW }
    fun cost(g: Gap, k: Int): Double {
        val shift = abs(g.center - expected[k]) / total
        if (shift > MAX_BOUNDARY_SHIFT) return Double.POSITIVE_INFINITY
        return shift - 0.12 * minOf(g.len, 60) / 60.0
    }
    // Pick one gap per boundary, in order, minimizing the total cost.
    val inf = Double.POSITIVE_INFINITY
    val best = Array(n - 1) { DoubleArray(gaps.size) { inf } }
    val from = Array(n - 1) { IntArray(gaps.size) { -1 } }
    for (j in gaps.indices) best[0][j] = cost(gaps[j], 0)
    for (k in 1 until n - 1) for (j in gaps.indices) {
        val c = cost(gaps[j], k)
        if (c == inf) continue
        for (p in 0 until j) if (best[k - 1][p] != inf && best[k - 1][p] + c < best[k][j]) { best[k][j] = best[k - 1][p] + c; from[k][j] = p }
    }
    var end = (gaps.indices).minByOrNull { best[n - 2][it] } ?: return null
    if (best[n - 2][end] == inf) return null
    val chosen = IntArray(n - 1)
    for (k in n - 2 downTo 0) { chosen[k] = end; if (k > 0) end = from[k][end] }
    val cuts = chosen.map { gaps[it] }

    // Parts: speech start .. cut1 .. cut2 .. speech end. Sanity-check each against its text length.
    val bounds = listOf(first) + cuts.map { it.center } + listOf(last + 1)
    val parts = ArrayList<ShortArray>(n)
    for (i in 0 until n) {
        val a = if (i == 0) first else cuts[i - 1].start + cuts[i - 1].len   // part starts where the gap before it ends
        val b = if (i == n - 1) last + 1 else cuts[i].start                  // and ends where the gap after it starts
        val dur = b - a
        val share = total * weights[i] / sumW
        if (dur * FRAME_MS < MIN_PART_MS || dur < 0.4 * share || dur > 2.2 * share) return null
        if ((a until b).none { !quiet[it] }) return null
        parts += trimEdges(samples, frame, a, b, rate)
    }
    check(bounds.size == n + 1)
    return parts
}

private fun trimEdges(samples: ShortArray, frame: Int, fromFrame: Int, toFrame: Int, rate: Int): ShortArray {
    val pad = rate * EDGE_PAD_MS / 1000
    val a = (fromFrame * frame - pad).coerceAtLeast(0)
    val b = (toFrame * frame + pad).coerceAtMost(samples.size)
    return samples.copyOfRange(a, b)
}

/**
 * Turns a WAV from an online engine into a canonical mono 16-bit WAV, tolerating what streaming servers write:
 * RIFF/data sizes of 0 or 0xFFFFFFFF (meaning "until the end of the file"), extra chunks, and stereo. Null if it is not
 * 16-bit PCM WAV at all.
 */
internal fun canonicalWav(bytes: ByteArray): ByteArray? {
    if (bytes.size < 46 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var at = 12
    var rate = 0; var channels = 0; var ok = false
    while (at + 8 <= bytes.size) {
        val tag = String(bytes, at, 4, Charsets.US_ASCII)
        val declared = buf.getInt(at + 4).toLong() and 0xffffffffL
        val body = at + 8
        if (tag == "fmt " && declared >= 16 && body + 16 <= bytes.size) {
            val encoding = buf.getShort(body).toInt() and 0xffff
            channels = buf.getShort(body + 2).toInt(); rate = buf.getInt(body + 4); val bits = buf.getShort(body + 14).toInt()
            // 0xFFFE is "extensible": the real format is 16-bit PCM in practice.
            ok = (encoding == 1 || encoding == 0xFFFE) && channels in 1..2 && bits == 16 && rate in 8_000..96_000
        } else if (tag == "data") {
            if (!ok) return null
            val remaining = (bytes.size - body).toLong()
            val size = if (declared == 0L || declared > remaining) remaining else declared
            val frames = (size / (2 * channels)).toInt()
            if (frames < 1) return null
            val view = ByteBuffer.wrap(bytes, body, frames * 2 * channels).order(ByteOrder.LITTLE_ENDIAN)
            val samples = ShortArray(frames) { var sum = 0; repeat(channels) { sum += view.short.toInt() }; (sum / channels).toShort() }
            return if (rate == DUB_SAMPLE_RATE) pcmToWav(rate, samples) else pcmToWav(DUB_SAMPLE_RATE, resampleTo(samples, rate, DUB_SAMPLE_RATE))
        }
        val next = body.toLong() + declared + (declared and 1)
        if (declared == 0xffffffffL || next > bytes.size) return null
        at = next.toInt()
    }
    return null
}

private fun resampleTo(input: ShortArray, from: Int, to: Int): ShortArray {
    val size = (input.size.toLong() * to / from).toInt().coerceAtLeast(1)
    return ShortArray(size) { i ->
        val pos = i.toDouble() * from / to
        val a = pos.toInt().coerceIn(0, input.size - 1)
        val b = (a + 1).coerceAtMost(input.size - 1)
        val f = pos - a
        (input[a] * (1 - f) + input[b] * f).toInt().toShort()
    }
}
