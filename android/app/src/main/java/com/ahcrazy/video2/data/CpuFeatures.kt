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

    private val auxvResult: Result<Long?> by lazy { runCatching { hwcap2Of(File("/proc/self/auxv").readBytes(), java.nio.ByteOrder.nativeOrder()) } }

    /** AT_HWCAP2, or null when it cannot be read (the published, non-debuggable build could not read it on a Galaxy S26 Ultra). */
    val hwcap2: Long? get() = auxvResult.getOrNull()

    /** The CPU feature names the kernel lists in /proc/cpuinfo (`sme`, `sme2` ...), or null when that cannot be read either. */
    val cpuInfoFeatures: Set<String>? by lazy { runCatching { featuresOf(File("/proc/cpuinfo").readText()) }.getOrNull() }

    /** The words of the `Features` line of /proc/cpuinfo (every core lists the same ones), or null when there is no such line. */
    internal fun featuresOf(cpuInfo: String): Set<String>? {
        val line = cpuInfo.lineSequence().firstOrNull { it.trimStart().startsWith("Features") && ':' in it } ?: return null
        return line.substringAfter(':').trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet().ifEmpty { null }
    }

    /** Why [hwcap2] is unknown, in a few words for the log; null when it was read. */
    private fun whyUnknown(): String? = when {
        hwcap2 != null -> null
        auxvResult.isFailure -> auxvResult.exceptionOrNull()?.let { it.javaClass.simpleName + ": " + it.message.orEmpty().take(60) }
        else -> "no AT_HWCAP2 entry"
    }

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

    /**
     * One line for the log. When the auxiliary vector cannot be read the SME flags are unknown, not false: the line says so, shows
     * what /proc/cpuinfo lists instead, and says that ONNX Runtime keeps its KleidiAI kernels off in that case (see [avoidSmeKernels]).
     */
    fun describe(): String {
        val raw = hwcap2
        if (raw != null) return "hwcap2=${raw.toString(16)} sme=$hasSme sme2=$hasSme2"
        val info = cpuInfoFeatures
        val listed = if (info == null) "cpuinfo unreadable" else "cpuinfo sme=${"sme" in info} sme2=${"sme2" in info}"
        return "hwcap2=unknown (${whyUnknown()}) sme=unknown, $listed; KleidiAI kernels stay off"
    }
}

/**
 * Keeps ONNX Runtime off its KleidiAI (SME) kernels on phones that advertise SME (or when that cannot be read): those
 * kernels end the whole process with SIGILL on some of them. The plain Arm kernels are used instead.
 */
internal fun OrtSession.SessionOptions.avoidSmeKernels(): OrtSession.SessionOptions = apply {
    if (CpuFeatures.hwcap2 == null || CpuFeatures.hasSme) runCatching { addConfigEntry("mlas.disable_kleidiai", "1") }
}
