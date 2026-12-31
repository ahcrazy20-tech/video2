package com.ahcrazy.video2.data.dubbing

import android.content.Context
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import com.ahcrazy.video2.data.DiagLog
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

internal fun egyptianRuntimePresent(context: Context): Boolean =
    File(context.applicationInfo.nativeLibraryDir, "libkader_egyptian_tts.so").isFile ||
        com.ahcrazy.video2.BuildConfig.EGYPTIAN_TTS_PACKAGED

internal data class EgyptianSynthesisMetrics(val elapsedMs: Long, val loadMs: Long, val pssKb: Long, val bytes: Long)

/** Called only on the voice worker thread, except cancel which may run concurrently. */
internal class EgyptianSynthesisWorker(private val application: () -> Context) {
    private val lock = Any()
    private var handle = 0L
    private var loaded: EgyptianTtsModel? = null
    private var activeToken: String? = null

    fun cancel(token: String) = synchronized(lock) {
        if (activeToken == token && handle != 0L) runCatching { EgyptianNative.cancel(handle) }
        Unit
    }

    fun release() = synchronized(lock) {
        val old = handle
        handle = 0
        loaded = null
        activeToken = null
        if (old != 0L) EgyptianNative.close(old)
    }

    fun speak(token: String, cancelled: AtomicBoolean, data: Bundle): EgyptianSynthesisMetrics {
        val began = SystemClock.elapsedRealtime()
        var loadMs = 0L
        fun check() { if (cancelled.get()) throw CancellationException("Egyptian synthesis cancelled") }
        check()
        val model = EgyptianTtsModel.entries.firstOrNull { it.id == data.getString("model") } ?: error("Unknown TTS model")
        val store = EgyptianTtsModels(application())
        kotlin.check(egyptianRuntimePresent(application())) { "Egyptian TTS runtime not packaged" }
        if (loaded != model || handle == 0L) {
            release()
            kotlin.check(store.canOpen()) { "Insufficient available memory for Egyptian TTS" }
            val path = store.weights(model).absolutePath
            val opened = EgyptianNative.open(path.toByteArray(Charsets.UTF_8), model.voiceTut, 4)
            kotlin.check(opened != 0L) { "Model initialization failed" }
            synchronized(lock) { handle = opened; loaded = model }
            loadMs = SystemClock.elapsedRealtime() - began
        }
        var succeeded = false
        try {
            synchronized(lock) { check(); activeToken = token }
            EgyptianNative.speak(handle, requireNotNull(data.getString("text")).toByteArray(Charsets.UTF_8),
                requireNotNull(data.getShortArray("pcm")), data.getInt("rate"),
                requireNotNull(data.getString("transcript")).toByteArray(Charsets.UTF_8),
                requireNotNull(data.getString("out")).toByteArray(Charsets.UTF_8), 16)
            check()
            val bytes = File(requireNotNull(data.getString("out"))).length()
            check()
            succeeded = true
            return EgyptianSynthesisMetrics(SystemClock.elapsedRealtime() - began, loadMs,
                runCatching { Debug.getPss() }.getOrDefault(-1L), bytes)
        } finally {
            synchronized(lock) { activeToken = null }
            // The native ABI requires a new session after cancellation. Also reset after errors.
            if (!succeeded) release()
        }
    }
}

internal class EgyptianRemote(context: Context, private val model: EgyptianTtsModel,
                              private val refs: Map<String, EgyptianVoiceBank.Reference>) : OnnxRemote(context), SupertonicVoice {
    private var successfulCalls = 0
    override fun speak(prepared: String, voice: String, output: File, check: () -> Unit, slotSeconds: Double) {
        val ref = refs[voice] ?: error("Missing authorised reference: $voice")
        check()
        val result = request(SupertonicService.MSG_EGYPTIAN_SPEAK, Bundle().apply {
            putString("token", UUID.randomUUID().toString())
            putString("model", model.id)
            putString("text", prepared)
            putShortArray("pcm", ref.pcm)
            putInt("rate", ref.rate)
            putString("transcript", ref.transcript)
            putString("out", output.absolutePath)
        }, check)
        successfulCalls++
        if (successfulCalls == 1 || successfulCalls % 25 == 0) {
            DiagLog.log("local-inference", "tts model=${model.id}; fresh=$successfulCalls; bytes=${result.getLong("bytes")}; " +
                "ms=${result.getLong("elapsedMs")}; loadMs=${result.getLong("loadMs")}; sampledPssKb=${result.getLong("pssKb", -1L)}")
        }
    }
}
