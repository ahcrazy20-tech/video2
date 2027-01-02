package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.data.avoidSmeKernels
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.groqSpeechText
import com.ahcrazy.video2.data.live.LiveSegmenter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.coroutines.coroutineContext

/** Runs the downloaded Supertonic 3 model on the phone. No network and no quota. */
/** [level]: 0 = default, 1 = basic graph optimisation and two threads, 2 = no optimisation and one thread (used after a native crash). */
internal class SupertonicEngine(context: Context, private val level: Int = 0) : AutoCloseable {
    private val root = SupertonicModel.dir(context)
    private val env = OrtEnvironment.getEnvironment()
    private val indexer: JSONArray by lazy { JSONArray(File(root, "onnx/unicode_indexer.json").readText()) }
    private val config: JSONObject by lazy { JSONObject(File(root, "onnx/tts.json").readText()) }
    private val opened = mutableListOf<OrtSession>()
    private val styles = HashMap<String, Pair<OnnxTensor, OnnxTensor>>()

    private fun session(name: String): OrtSession {
        val threads = when (level) {
            0 -> Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            1 -> 2
            else -> 1
        }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setOptimizationLevel(when (level) {
                0 -> OrtSession.SessionOptions.OptLevel.ALL_OPT
                1 -> OrtSession.SessionOptions.OptLevel.BASIC_OPT
                else -> OrtSession.SessionOptions.OptLevel.NO_OPT
            })
            avoidSmeKernels()
            // XNNPACK accelerates ARM64 Conv1D/MatMul when KleidiAI is disabled; level >= 1 falls back to plain CPU.
            if (level == 0) runCatching { addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }
        }
        return env.createSession(File(root, "onnx/$name").absolutePath, options).also { opened += it }
    }

    private val durations by lazy { session("duration_predictor.onnx") }
    private val encoder by lazy { session("text_encoder.onnx") }
    private val estimator by lazy { session("vector_estimator.onnx") }
    private val vocoder by lazy { session("vocoder.onnx") }

    private fun floats(values: FloatArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape)

    private fun style(voice: String): Pair<OnnxTensor, OnnxTensor> = styles.getOrPut(voice) {
        val json = JSONObject(File(root, "voice_styles/$voice.json").readText())
        fun tensor(key: String): OnnxTensor {
            val entry = json.getJSONObject(key)
            val dims = entry.getJSONArray("dims")
            val flat = ArrayList<Float>(16_000)
            fun walk(a: JSONArray) {
                for (i in 0 until a.length()) {
                    val v = a.get(i)
                    if (v is JSONArray) walk(v) else flat += (v as Number).toFloat()
                }
            }
            walk(entry.getJSONArray("data"))
            return floats(flat.toFloatArray(), *LongArray(dims.length()) { dims.getLong(it) })
        }
        tensor("style_ttl") to tensor("style_dp")
    }

    /** Speaks [prepared] (see [SupertonicText.prepare]) into a 16-bit mono WAV. */
    @Synchronized fun speak(prepared: String, voice: String, output: File, speed: Float = 1.05f, steps: Int = 5, check: () -> Unit = {}, slotSeconds: Double = 0.0) {
        val ids = prepared.map { c -> indexer.optLong(c.code, -1L) }.filter { it >= 0 }.toLongArray()
        require(ids.isNotEmpty()) { "no speakable text" }
        val (ttl, dp) = style(voice)
        val length = ids.size.toLong()
        val rate = config.getJSONObject("ae").getInt("sample_rate")
        val chunk = config.getJSONObject("ae").getInt("base_chunk_size") * config.getJSONObject("ttl").getInt("chunk_compress_factor")
        val latentDim = config.getJSONObject("ttl").getInt("latent_dim") * config.getJSONObject("ttl").getInt("chunk_compress_factor")
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, length)).use { textIds ->
            floats(FloatArray(ids.size) { 1f }, 1, 1, length).use { textMask ->
                val seconds = durations.run(mapOf("text_ids" to textIds, "style_dp" to dp, "text_mask" to textMask)).use { result ->
                    val predicted = (result[0] as OnnxTensor).floatBuffer.get(0)
                    // A slot is given: speak at the pace that fits it (never slower than a relaxed 0.92x, never faster than 1.3x),
                    // so the later pitch-keeping squeeze has little left to do and the voice stays natural.
                    val pace = if (slotSeconds > 0.2) (predicted / slotSeconds).toFloat().coerceIn(0.92f, 1.3f) else speed
                    predicted / pace
                }
                check()
                val samples = (seconds * rate).toInt().coerceIn(1, rate * 60)
                val frames = (samples + chunk - 1) / chunk
                val random = java.util.Random(seedFor(voice, prepared))
                val runSteps = adaptiveSteps(seconds.toDouble(), steps)
                var latent = FloatArray(latentDim * frames) { random.nextGaussian().toFloat() }
                encoder.run(mapOf("text_ids" to textIds, "style_ttl" to ttl, "text_mask" to textMask)).use { encoded ->
                    val embedding = encoded[0] as OnnxTensor
                    floats(FloatArray(frames) { 1f }, 1, 1, frames.toLong()).use { latentMask ->
                        floats(floatArrayOf(runSteps.toFloat()), 1).use { total ->
                            for (step in 0 until runSteps) {
                                check()
                                floats(latent, 1, latentDim.toLong(), frames.toLong()).use { noisy ->
                                    floats(floatArrayOf(step.toFloat()), 1).use { current ->
                                        estimator.run(mapOf("noisy_latent" to noisy, "text_emb" to embedding, "style_ttl" to ttl,
                                            "text_mask" to textMask, "latent_mask" to latentMask, "current_step" to current,
                                            "total_step" to total)).use { result ->
                                            val buffer = (result[0] as OnnxTensor).floatBuffer
                                            latent = FloatArray(buffer.remaining()).also { buffer.get(it) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                floats(latent, 1, latentDim.toLong(), frames.toLong()).use { denoised ->
                    vocoder.run(mapOf("latent" to denoised)).use { result ->
                        val buffer = (result[0] as OnnxTensor).floatBuffer
                        val pcm = ShortArray(minOf(samples, buffer.remaining())) { (buffer.get().coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
                        output.writeBytes(LiveSegmenter.wav(pcm, rate))
                    }
                }
            }
        }
    }

    @Synchronized override fun close() {
        styles.values.forEach { it.first.close(); it.second.close() }
        styles.clear()
        // The lazy sessions cannot be reopened: an engine is used for one dub and then dropped.
        opened.forEach { runCatching { it.close() } }
        opened.clear()
    }

    companion object {
        internal fun seedFor(voice: String, text: String): Long =
            (voice.hashCode().toLong() shl 32) xor (text.hashCode().toLong() and 0xffff_ffffL)

        internal fun adaptiveSteps(seconds: Double, baseSteps: Int = 5): Int = when {
            baseSteps < 4 -> baseSteps
            seconds < 1.2 -> minOf(baseSteps, 4)
            seconds > 4.0 -> maxOf(baseSteps, 6)
            else -> baseSteps
        }
    }
}

/** The offline voices as a backup engine of the Gemini dub: gender from the cast, the line's laugh or sigh kept. */
internal class SupertonicSpeechFallback(private val engine: SupertonicVoice, private val onSwitch: suspend () -> Unit = {}) : GeminiSpeechFallback {
    override var active: Boolean = false
        private set

    override suspend fun activate() {
        if (active) return
        active = true
        onSwitch()
    }

    override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
        val speaker = direction.matches.getValue(line.number).speaker
        val character = direction.cast.first { it.id == speaker }
        val feminine = character.preset.register == GeminiRegister.FEMININE
        val sameGender = direction.cast.filter { (it.preset.register == GeminiRegister.FEMININE) == feminine }.map { it.id }
        val spoken = groqSpeechText(line.text)
        val performance = direction.performance[line.number]
        val text = SupertonicText.withReaction(spoken, performance?.reaction, performance?.reactionFirst == true)
        withContext(Dispatchers.Default) {
            val job = coroutineContext
            engine.speak(SupertonicText.prepare(text, edgeLanguageOf(spoken)), SupertonicText.voiceName(feminine, speaker, sameGender),
                output, check = { job.ensureActive() }, slotSeconds = line.frames.toDouble() / DUB_SAMPLE_RATE)
        }
        return SpeechPcmHint.HEADER
    }
}
