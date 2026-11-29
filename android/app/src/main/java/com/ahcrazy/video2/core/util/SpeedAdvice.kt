package com.ahcrazy.video2.core.util

/** One measured configuration. [runMs] is null when the run failed. */
data class SpeechRun(val model: String, val gpu: Boolean, val fast: Boolean, val loadMs: Long, val runMs: Long?, val text: String = "")
data class TranslateRun(val model: String, val lines: Int, val loadMs: Long, val runMs: Long?)

object SpeedAdvice {
    /** A different setting must be clearly faster before it is worth recommending. */
    private const val GPU_GAIN = 0.90
    private const val FAST_GAIN = 0.75
    /** Typical subtitle density, only used to turn "seconds per line" into a whole-video guess. */
    const val LINES_PER_MINUTE = 14

    /** Start of the [size]-sample stretch with the most sound, so a silent intro is not measured. */
    fun loudestStart(samples: ShortArray, size: Int, step: Int = 16_000): Int {
        require(size > 0 && step > 0)
        if (samples.size <= size) return 0
        val blocks = LongArray((samples.size + step - 1) / step)
        for (i in samples.indices) blocks[i / step] += kotlin.math.abs(samples[i].toInt()).toLong()
        val width = (size + step - 1) / step
        var sum = 0L
        var best = -1L
        var at = 0
        for (i in blocks.indices) {
            sum += blocks[i]
            if (i >= width) sum -= blocks[i - width]
            val first = i - width + 1
            if (first >= 0 && sum > best) { best = sum; at = first }
        }
        return (at * step).coerceAtMost(samples.size - size)
    }

    /** Seconds of audio transcribed per second of waiting. */
    fun speed(clipMs: Long, run: SpeechRun): Double? = run.runMs?.takeIf { it > 0 }?.let { clipMs.toDouble() / it }

    /**
     * GPU and "fast" only win when they are clearly quicker than the safer choice: accurate
     * decoding on the processor.
     */
    fun bestSpeech(runs: List<SpeechRun>): SpeechRun? {
        val ok = runs.filter { (it.runMs ?: 0) > 0 }
        fun quickest(list: List<SpeechRun>) = list.minByOrNull { it.runMs!! }
        fun device(fast: Boolean): SpeechRun? {
            val cpu = quickest(ok.filter { !it.gpu && it.fast == fast })
            val gpu = quickest(ok.filter { it.gpu && it.fast == fast })
            return if (cpu == null) gpu else if (gpu != null && gpu.runMs!! < cpu.runMs!! * GPU_GAIN) gpu else cpu
        }
        val accurate = device(false)
        val fast = device(true)
        return if (accurate == null) fast else if (fast != null && fast.runMs!! < accurate.runMs!! * FAST_GAIN) fast else accurate
    }

    /** Rough waiting time for a video of [minutes] minutes, in seconds. */
    fun estimateSeconds(minutes: Int, clipMs: Long, speech: SpeechRun?, translator: TranslateRun?): Long? {
        val speed = speech?.let { speed(clipMs, it) } ?: return null
        var seconds = minutes * 60 / speed
        val run = translator?.runMs
        if (run != null && translator.lines > 0) seconds += minutes * LINES_PER_MINUTE * (run / 1000.0 / translator.lines)
        return Math.round(seconds)
    }
}
