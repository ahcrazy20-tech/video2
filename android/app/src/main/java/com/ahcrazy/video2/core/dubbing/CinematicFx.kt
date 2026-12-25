package com.ahcrazy.video2.core.dubbing

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Cinematic touches for a dubbed line, derived from the ORIGINAL sound: the room's echo, how far the microphone was,
 * how loud or soft the actor spoke, and when the mouth really started moving. It never touches the original's
 * music/effects (those play from the original track) and never alters the words, pitch or pace of the line itself.
 */
internal data class LineFx(
    /** 0..1 share of room echo mixed under the voice. */
    val wet: Float = 0f, val decaySec: Float = 0.3f,
    /** Low-pass cutoff in Hz for a distant microphone, 0 = untouched. */
    val lowpassHz: Int = 0,
    /** Level change in dB (whisper quieter, shout louder). */
    val gainDb: Float = 0f,
    /** Soft saturation for shouting, 0..1. */
    val drive: Float = 0f,
    /** Start the speech this many dub frames after the cue start (negative: before it, when the actor already talks) so it lines up with the mouth. */
    val shiftFrames: Int = 0,
    /** How long the actor really speaks in the original, from the first to the last voiced moment of the line, in dub frames (0 = unknown). */
    val voicedFrames: Int = 0) {
    val isNeutral: Boolean get() = wet <= 0.01f && lowpassHz == 0 && abs(gainDb) < 0.3f && drive <= 0f && shiftFrames == 0 && voicedFrames == 0
}

/** Per-10ms features of the original audio (RMS and RMS of the sample-to-sample difference, a brightness measure). */
internal class OriginalFeatures(val rms: FloatArray, val bright: FloatArray) {
    companion object { const val FRAME_MS = 10 }
}

internal object CinematicFx {
    private const val DB_FLOOR = -90f
    private fun db(x: Float) = if (x <= 1e-6f) DB_FLOOR else 20f * log10(x)
    private fun median(v: List<Float>): Float = if (v.isEmpty()) 0f else v.sorted().let { it[it.size / 2] }

    private fun frameOf(frames: Long) = (frames * 1000L / DUB_SAMPLE_RATE / OriginalFeatures.FRAME_MS).toInt()
    private fun mean(from: Int, to: Int, a: FloatArray): Float {
        val lo = from.coerceAtLeast(0); val hi = to.coerceAtMost(a.size)
        if (hi <= lo) return 0f
        var s = 0.0
        for (i in lo until hi) s += a[i].toDouble() * a[i]
        return sqrt(s / (hi - lo)).toFloat()
    }

    /** Works out the effect for every line from the original's features. Returns an empty map when it cannot tell. */
    fun analyse(features: OriginalFeatures, plan: DubPlan): Map<Int, LineFx> {
        val lines = plan.lines
        if (lines.isEmpty() || features.rms.size < 50) return emptyMap()
        val rms = features.rms
        // Room echo: how much of the voice is still ringing 150-400 ms after a line stops, when nobody speaks next.
        val decays = HashMap<Int, Float>()
        lines.forEachIndexed { i, l ->
            val e = frameOf(l.end)
            val next = lines.getOrNull(i + 1)?.let { frameOf(it.start) } ?: Int.MAX_VALUE
            if (next - e < 50) return@forEachIndexed
            val last = mean(e - 20, e, rms)
            val early = mean(e + 2, e + 17, rms)
            val late = mean(e + 17, e + 40, rms)
            if (last < 0.004f || early <= 1e-6f) return@forEachIndexed
            decays[i] = (late / early).coerceIn(0f, 1.2f)
        }
        val noiseFloor = median(rms.filter { it > 0f }.sorted().let { s -> if (s.isEmpty()) listOf(0f) else s.take(max(1, s.size / 10)) })
        val lineLevel = lines.map { l -> mean(frameOf(l.start), frameOf(l.end), rms) }
        val speakingLevels = lineLevel.filter { it > noiseFloor * 2f && it > 0.003f }
        val refDb = db(median(speakingLevels))
        val brightRatio = lines.mapIndexed { i, l ->
            val lvl = lineLevel[i]
            if (lvl <= 0.003f) null else mean(frameOf(l.start), frameOf(l.end), features.bright) / lvl
        }
        val refBright = median(brightRatio.filterNotNull())
        val out = LinkedHashMap<Int, LineFx>()
        lines.forEachIndexed { i, l ->
            // Neighbouring lines share a room, so average a few for steadiness.
            val near = (i - 5..i + 5).mapNotNull { decays[it] }
            val d = if (near.size >= 2) median(near) else decays.values.toList().let { if (it.size >= 3) median(it) else null }
            var wet = 0f; var decay = 0.3f
            if (d != null) {
                val room = ((d - 0.30f) / 0.55f).coerceIn(0f, 1f)
                wet = room * 0.28f
                decay = 0.25f + room * 0.9f
            }
            // Mic distance: a duller line than usual was far from the microphone.
            var lowpass = 0; var distGain = 0f
            val b = brightRatio[i]
            if (b != null && refBright > 0f) {
                val far = ((1f - b / refBright - 0.12f) / 0.45f).coerceIn(0f, 1f)
                if (far > 0.05f) { lowpass = (7000 - far * 3800f).toInt(); distGain = -2.5f * far; wet = min(0.35f, wet + far * 0.08f) }
            }
            // Intensity: follow how much louder or softer than usual the actor spoke.
            var gain = 0f; var drive = 0f
            val lvl = lineLevel[i]
            if (lvl > 0.003f && speakingLevels.size >= 4) {
                val rel = db(lvl) - refDb
                if (abs(rel) > 2.5f) gain = (0.6f * rel).coerceIn(-7f, 5f)
                if (rel > 6f) drive = ((rel - 6f) / 8f).coerceIn(0f, 0.6f)
            }
            // Lip-sync: where the voice really starts in the original, near the cue start.
            var shift = 0
            val s = frameOf(l.start)
            val windowFloor = max(noiseFloor * 1.5f, 0.004f)
            val thr = max(windowFloor * 2f, mean(s, frameOf(l.end), rms) * 0.35f)
            val limit = min(s + 45, frameOf(l.end))
            for (f in s.coerceAtLeast(0)..limit) {
                if (f + 2 < rms.size && rms[f] > thr && rms[f + 1] > thr && rms[f + 2] > thr) {
                    shift = ((f - s) * OriginalFeatures.FRAME_MS * DUB_SAMPLE_RATE / 1000)
                    break
                }
            }
            if (shift < DUB_SAMPLE_RATE / 20) shift = 0 // under 50 ms is not worth moving
            // The other way: the actor is already talking when the cue starts (a late subtitle), so the dub would come after the mouth.
            // The voice's real start is where the loud run before the cue begins, never before the previous cue ended and never
            // more than 0.4 s back. A run with no clear start inside that window (steady noise or music) is not trusted.
            if (shift == 0 && s >= 3 && s + 2 < rms.size && rms[s] > thr && rms[s + 1] > thr && rms[s + 2] > thr) {
                val floor = max(if (i > 0) frameOf(lines[i - 1].end) + 2 else 0, s - 40)
                var f0 = s - 1
                while (f0 >= floor && rms[f0] > thr) f0--
                if (f0 >= floor && f0 < s - 1) {
                    val back = (s - (f0 + 1)) * OriginalFeatures.FRAME_MS * DUB_SAMPLE_RATE / 1000
                    if (back >= DUB_SAMPLE_RATE / 15) shift = -back // 65 ms or more
                }
            }
            // Where the voice really stops: the last loud stretch before the cue end (plus a little after it, before the next cue).
            var voiced = 0
            val nextStart = lines.getOrNull(i + 1)?.let { frameOf(it.start) } ?: Int.MAX_VALUE
            val tailEnd = min(frameOf(l.end) + 25, nextStart - 1).coerceAtMost(rms.size - 3)
            val onset = s + shift * 1000 / DUB_SAMPLE_RATE / OriginalFeatures.FRAME_MS
            var f = tailEnd
            while (f > onset + 20) {
                if (rms[f] > thr && rms[f + 1] > thr && rms[f + 2] > thr) {
                    voiced = ((f + 3 - onset) * OriginalFeatures.FRAME_MS * DUB_SAMPLE_RATE / 1000)
                    break
                }
                f--
            }
            val fx = LineFx(wet, decay, lowpass, gain + distGain, drive, shift, voiced)
            if (!fx.isNeutral) out[l.number] = fx
        }
        return out
    }

    fun apply(speech: ShortArray, fx: LineFx, maxTail: Int): ShortArray {
        if (fx.wet <= 0.01f && fx.lowpassHz == 0 && abs(fx.gainDb) < 0.3f && fx.drive <= 0f) return speech
        val tail = if (fx.wet > 0.01f) min(maxTail.coerceAtLeast(0), (fx.decaySec * DUB_SAMPLE_RATE * 0.8f).toInt()) else 0
        val n = speech.size + tail
        val x = FloatArray(n) { if (it < speech.size) speech[it] / 32768f else 0f }
        if (fx.lowpassHz > 0) {
            val a = (1f - kotlin.math.exp(-2.0 * Math.PI * fx.lowpassHz / DUB_SAMPLE_RATE)).toFloat()
            var y1 = 0f; var y2 = 0f
            for (i in x.indices) { y1 += a * (x[i] - y1); y2 += a * (y1 - y2); x[i] = y2 }
        }
        if (fx.wet > 0.01f) {
            val wetSig = reverb(x, fx.decaySec)
            val dry = 1f - fx.wet * 0.5f
            for (i in x.indices) x[i] = x[i] * dry + wetSig[i] * fx.wet
        }
        val g = 10f.pow(fx.gainDb / 20f)
        for (i in x.indices) {
            var v = x[i] * g
            if (fx.drive > 0f) v = (1f - fx.drive) * v + fx.drive * tanh(v * 1.8f) / 1.1f
            x[i] = v
        }
        capStrength(x, speech.size, speech)
        return ShortArray(n) { (x[it] * 32767f).coerceIn(-32768f, 32767f).toInt().toShort() }
    }

    /** Hard limits on how far the effects may move a line, measured on the rendered result (not just the settings). */
    const val MAX_BOOST_DB = 5.5f
    const val MAX_CUT_DB = 8f
    /** The echo tail may carry at most this share of the speech's RMS. */
    const val MAX_TAIL_RATIO = 0.45f
    const val PEAK_CEILING = 0.97f

    private fun rmsOf(a: FloatArray, from: Int, to: Int): Float {
        if (to <= from) return 0f
        var s = 0.0
        for (i in from until to) s += a[i].toDouble() * a[i]
        return sqrt(s / (to - from)).toFloat()
    }

    /** Rescales [x] in place so the speech part is within the boost/cut limits, the tail is not louder than allowed, and nothing passes the ceiling. */
    internal fun capStrength(x: FloatArray, speechLen: Int, original: ShortArray) {
        val inRms = rmsOf(FloatArray(original.size) { original[it] / 32768f }, 0, original.size)
        val outRms = rmsOf(x, 0, speechLen)
        if (inRms > 1e-4f && outRms > 1e-6f) {
            val changeDb = 20f * log10(outRms / inRms)
            val fix = when {
                changeDb > MAX_BOOST_DB -> 10f.pow((MAX_BOOST_DB - changeDb) / 20f)
                changeDb < -MAX_CUT_DB -> 10f.pow((-MAX_CUT_DB - changeDb) / 20f)
                else -> 1f
            }
            if (fix != 1f) for (i in x.indices) x[i] *= fix
        }
        if (x.size > speechLen) {
            val speechRms = rmsOf(x, 0, speechLen)
            val tailRms = rmsOf(x, speechLen, x.size)
            if (speechRms > 1e-6f && tailRms > speechRms * MAX_TAIL_RATIO) {
                val k = speechRms * MAX_TAIL_RATIO / tailRms
                for (i in speechLen until x.size) x[i] *= k
            }
        }
        var peak = 0f
        for (v in x) peak = max(peak, abs(v))
        if (peak > PEAK_CEILING) { val k = PEAK_CEILING / peak; for (i in x.indices) x[i] *= k }
    }

    /** Small Schroeder room: four combs and two all-passes, scaled so the tail dies in about [decaySec] seconds. */
    private fun reverb(input: FloatArray, decaySec: Float): FloatArray {
        val delaysMs = floatArrayOf(29.7f, 37.1f, 41.1f, 43.7f)
        val out = FloatArray(input.size)
        for (ms in delaysMs) {
            val d = (ms * DUB_SAMPLE_RATE / 1000f).toInt()
            val fb = 10f.pow(-3f * ms / 1000f / decaySec.coerceAtLeast(0.1f)).coerceIn(0f, 0.93f)
            val buf = FloatArray(d)
            var p = 0
            for (i in input.indices) {
                val y = buf[p]
                buf[p] = input[i] + y * fb
                p = (p + 1) % d
                out[i] += y * 0.25f
            }
        }
        for ((ms, g) in listOf(5.0f to 0.7f, 1.7f to 0.7f)) {
            val d = (ms * DUB_SAMPLE_RATE / 1000f).toInt().coerceAtLeast(1)
            val buf = FloatArray(d)
            var p = 0
            for (i in out.indices) {
                val bufOut = buf[p]
                val v = out[i] + bufOut * g
                buf[p] = v
                out[i] = bufOut - g * v
                p = (p + 1) % d
            }
        }
        return out
    }
}
