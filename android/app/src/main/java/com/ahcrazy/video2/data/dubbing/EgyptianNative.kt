package com.ahcrazy.video2.data.dubbing

// Only loaded inside the dedicated voice service; ARM64 runtime is separately build-gated.
// Reference voices must be consented and accurately transcribed. One session per process,
// serialized calls; cancel may run concurrently, but never close until speak returns.
internal object EgyptianNative {
    init { System.loadLibrary("kader_egyptian_tts") }
    external fun open(modelPath: ByteArray, voiceTut: Boolean, threads: Int): Long
    external fun speak(handle: Long, text: ByteArray, reference: ShortArray, rate: Int,
        transcript: ByteArray, output: ByteArray, steps: Int)
    external fun cancel(handle: Long)
    external fun close(handle: Long)
}
