package com.ahcrazy.video2.data.dubbing

import android.content.Context
import android.media.AudioFormat
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.dubbing.DubVoice
import com.ahcrazy.video2.core.dubbing.DubVoices
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.data.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

private fun Voice.toChoice() = DubVoice(name, locale.toLanguageTag(), isNetworkConnectionRequired,
    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in features.orEmpty(), quality, latency)

/** An engine is scoped to one query or render. A wedged third-party Binder is quarantined on its worker. */
internal class AndroidDubEngine private constructor(private val tts: TextToSpeech) {
    // Android TTS submits synchronous Binder calls to a third-party engine. A stalled Binder must not hold the render coroutine.
    private val calls = Executors.newSingleThreadExecutor { task -> Thread(task, "kadr-android-tts").apply { isDaemon = true } }
    private var unusable = false

    private suspend fun <T> call(timeoutMs: Long, issue: DubIssue, line: Int? = null, block: () -> T): T {
        if (unusable) throw DubFailure(issue, line)
        val result = CompletableDeferred<Result<T>>()
        val future = calls.submit(Runnable { result.complete(runCatching(block)) })
        val answer = try { withTimeoutOrNull(timeoutMs) { result.await() } }
        catch (e: CancellationException) { unusable = true; future.cancel(true); throw e }
        if (answer == null) {
            unusable = true
            future.cancel(true)
            DiagLog.log("dub", "Android TTS Binder did not reply in ${timeoutMs / 1000}s${line?.let { " (cue $it)" }.orEmpty()}")
            throw DubFailure(issue, line)
        }
        return answer.getOrThrow()
    }

    private suspend fun release() {
        // Queue cleanup on the same worker. If Android has wedged its Binder, the cancelled dub can still finish unwinding.
        val closed = CompletableDeferred<Unit>()
        calls.execute {
            try {
                runCatching { tts.stop() }
                runCatching { tts.setOnUtteranceProgressListener(null) }
                runCatching { tts.shutdown() }
            } finally { closed.complete(Unit) }
        }
        calls.shutdown()
        withContext(NonCancellable) { withTimeoutOrNull(5_000) { closed.await() } }
    }

    suspend fun catalog(): DubVoices = call(12_000, DubIssue.NO_ENGINE) {
        val engine = tts.defaultEngine
        val label = tts.engines.firstOrNull { it.name == engine }?.label
        DubVoices(tts.voices.orEmpty().map { it.toChoice() }
            .filter { it.language.isNotBlank() && it.id.isNotBlank() }.distinctBy { it.tag to it.id },
            tts.defaultVoice?.name, engine, label)
    }

    suspend fun select(voice: DubVoice, preferredEngine: String?): Unit = call(12_000, DubIssue.VOICE_CHANGED) {
        if (voice.provider != DubProvider.ANDROID || tts.defaultEngine != preferredEngine) throw DubFailure(DubIssue.VOICE_CHANGED)
        val actual = tts.voices.orEmpty().firstOrNull { it.name == voice.id && it.locale.toLanguageTag() == voice.tag }
            ?: throw DubFailure(DubIssue.VOICE_CHANGED)
        val access = actual.toChoice()
        if (access.needsDownload) throw DubFailure(DubIssue.NEEDS_DOWNLOAD)
        // If the engine changed the catalog after auditioning, don't silently use a network voice.
        if (access.network != voice.network || tts.setVoice(actual) != TextToSpeech.SUCCESS ||
            tts.voice?.toChoice()?.let { it.id == voice.id && it.tag == voice.tag && it.network == voice.network } != true) {
            throw DubFailure(DubIssue.VOICE_CHANGED)
        }
        Unit
    }

    suspend fun synthesize(line: DubLine, output: File): SpeechPcmHint {
        currentCoroutineContext().ensureActive()
        if (line.text.length > TextToSpeech.getMaxSpeechInputLength()) throw DubFailure(DubIssue.CUE_TOO_LONG, line.number)
        val id = UUID.randomUUID().toString()
        val complete = CompletableDeferred<Int>()
        val hint = AtomicReference(SpeechPcmHint.HEADER)
        val listener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onBeginSynthesis(utteranceId: String?, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
                if (utteranceId == id && audioFormat == AudioFormat.ENCODING_PCM_FLOAT) hint.set(SpeechPcmHint.FLOAT32)
            }
            override fun onDone(utteranceId: String?) { if (utteranceId == id) complete.complete(TextToSpeech.SUCCESS) }
            @Deprecated("Legacy engine callback")
            override fun onError(utteranceId: String?) { if (utteranceId == id) complete.complete(TextToSpeech.ERROR) }
            override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) complete.complete(errorCode) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id) complete.complete(TextToSpeech.STOPPED) }
        }
        output.delete()
        call<Unit>(15_000, DubIssue.SYNTHESIS, line.number) {
            if (tts.setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS ||
                tts.synthesizeToFile(line.text, Bundle(), output, id) != TextToSpeech.SUCCESS) {
                throw DubFailure(DubIssue.SYNTHESIS, line.number)
            }
            Unit
        }
        when (withTimeoutOrNull(60_000) { complete.await() }) {
            null -> {
                unusable = true
                DiagLog.log("dub", "Android TTS: no completion for cue ${line.number} in 60s")
                throw DubFailure(DubIssue.SYNTHESIS, line.number)
            }
            TextToSpeech.SUCCESS -> if (!output.isFile) throw DubFailure(DubIssue.SYNTHESIS, line.number)
            TextToSpeech.ERROR_NOT_INSTALLED_YET -> throw DubFailure(DubIssue.NEEDS_DOWNLOAD, line.number)
            TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT -> throw DubFailure(DubIssue.NEEDS_NETWORK, line.number)
            else -> throw DubFailure(DubIssue.SYNTHESIS, line.number)
        }
        // The next call installs its own listener; IDs ensure a late callback cannot complete another cue.
        return hint.get()
    }

    companion object {
        suspend fun <T> use(context: Context, action: suspend (AndroidDubEngine) -> T): T = withContext(Dispatchers.IO) {
            val initialized = CompletableDeferred<Int>()
            val tts = TextToSpeech(context.applicationContext) { status -> initialized.complete(status) }
            val engine = AndroidDubEngine(tts)
            try {
                if (withTimeoutOrNull(12_000) { initialized.await() } != TextToSpeech.SUCCESS) throw DubFailure(DubIssue.NO_ENGINE)
                action(engine)
            } finally { engine.release() }
        }
    }
}

/** The phone's own voice as the last engine for a line: offline, free and unlimited, but one voice for every speaker. */
internal class DeviceSpeechFallback(private val engine: AndroidDubEngine) : GeminiSpeechFallback {
    override var active: Boolean = false
        private set
    override suspend fun activate() { active = true }
    override suspend fun synthesize(line: com.ahcrazy.video2.core.dubbing.DubLine, direction: com.ahcrazy.video2.core.dubbing.GeminiDirection,
                                    output: File): SpeechPcmHint = engine.synthesize(line, output)
}
