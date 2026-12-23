package com.ahcrazy.video2.data

import ai.onnxruntime.OrtSession
import java.io.File

/**
 * What the CPU advertises, read from the process's own auxiliary vector (AT_HWCAP2). Some phones (Snapdragon 8 Elite Gen 5)
 * advertise SME but cannot run the SME2 instructions that ONNX Runtime's KleidiAI kernels use; the process ends with SIGILL.
 */
internal object CpuFeatures {
    private const val AT_HWCAP2 = 26L
    private const val HWCAP2_SME = 1L shl 23
    private const val HWCAP2_SME2 = 1L shl 37

    /** AT_HWCAP2, or null when it cannot be read. */
    val hwcap2: Long? by lazy { runCatching { hwcap2Of(File("/proc/self/auxv").readBytes(), java.nio.ByteOrder.nativeOrder()) }.getOrNull() }

    /** The AT_HWCAP2 value in an auxiliary vector (pairs of 64-bit type and value), or null when it has none. */
    internal fun hwcap2Of(auxv: ByteArray, order: java.nio.ByteOrder): Long? {
        val buffer = java.nio.ByteBuffer.wrap(auxv).order(order)
        while (buffer.remaining() >= 16) {
            val type = buffer.long; val value = buffer.long
            if (type == AT_HWCAP2) return value
            if (type == 0L) break
        }
        return null
    }

    val hasSme: Boolean get() = hwcap2?.let { it and HWCAP2_SME != 0L } == true
    val hasSme2: Boolean get() = hwcap2?.let { it and HWCAP2_SME2 != 0L } == true

    fun describe(): String = "hwcap2=${hwcap2?.toString(16) ?: "unknown"} sme=$hasSme sme2=$hasSme2"
}

/**
 * Keeps ONNX Runtime off its KleidiAI (SME) kernels on phones that advertise SME (or when that cannot be read): those
 * kernels end the whole process with SIGILL on some of them. The plain Arm kernels are used instead.
 */
internal fun OrtSession.SessionOptions.avoidSmeKernels(): OrtSession.SessionOptions = apply {
    if (CpuFeatures.hwcap2 == null || CpuFeatures.hasSme) runCatching { addConfigEntry("mlas.disable_kleidiai", "1") }
}
