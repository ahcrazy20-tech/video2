package com.ahcrazy.video2.data.dubbing

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.ahcrazy.video2.core.dubbing.Fbank
import com.ahcrazy.video2.data.avoidSmeKernels
import java.nio.FloatBuffer

/** Runs the speaker model on one clip. Lives in the voice process (see [SupertonicService]), never in the app's own process. */
internal class SpeakerEmbedder(context: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(SpeakerModel.file(context.applicationContext).absolutePath,
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(4); avoidSmeKernels() })

    fun embed(pcm: ShortArray): FloatArray? {
        val rows = Fbank.compute(pcm)
        if (rows.size < 50) return null
        val flat = FloatArray(rows.size * Fbank.MELS)
        rows.forEachIndexed { i, r -> System.arraycopy(r, 0, flat, i * Fbank.MELS, Fbank.MELS) }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(flat), longArrayOf(1, rows.size.toLong(), Fbank.MELS.toLong())).use { input ->
            session.run(mapOf(session.inputNames.first() to input)).use { result ->
                @Suppress("UNCHECKED_CAST")
                return (result[0].value as Array<FloatArray>)[0]
            }
        }
    }

    override fun close() { runCatching { session.close() } }
}
