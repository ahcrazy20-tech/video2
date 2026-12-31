package com.ahcrazy.video2.data.offline

import android.os.CancellationSignal
import android.os.Debug
import android.os.OperationCanceledException
import android.os.SystemClock
import com.ahcrazy.video2.data.DiagLog
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File

// The upstream recognizer returns text, not alignment or a detected language.
internal val qwenSourceNames = mapOf(
    "en" to "English", "zh" to "Chinese", "ar" to "Arabic", "de" to "German",
    "fr" to "French", "es" to "Spanish", "pt" to "Portuguese", "it" to "Italian",
    "ja" to "Japanese", "ko" to "Korean", "ru" to "Russian", "hi" to "Hindi",
    "tr" to "Turkish", "th" to "Thai", "vi" to "Vietnamese", "id" to "Indonesian"
)
private const val FRAMES_PER_CS = SAMPLE_RATE / 100
private const val MAX_SPAN_CS = 800
private const val MAX_EXTRACT = 1_900L * MIB
private const val ARCHIVE_DIR = "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25"
private val required = setOf("conv_frontend.onnx", "encoder.int8.onnx", "decoder.int8.onnx",
    "tokenizer/vocab.json", "tokenizer/merges.txt", "tokenizer/tokenizer_config.json")

/** Preserve noisy or potentially missed VAD gaps; only skip near-silent PCM.
 * Split long spans at the quietest 20ms block around the preferred boundary.
 * The output describes actual PCM ranges, not invented word timestamps. */
internal fun qwenSpans(pcm: ShortArray, bounds: IntArray): List<IntRange> {
    val duration = pcm.size / FRAMES_PER_CS
    require(bounds.size % 2 == 0 && bounds.size <= 512)
    fun quiet(a: Int, b: Int) = (a * FRAMES_PER_CS until b * FRAMES_PER_CS).all {
        pcm[it].toInt() in -32..32
    }
    val ranges = mutableListOf<Pair<Int, Int>>()
    var cursor = 0
    for (i in bounds.indices step 2) {
        val start = bounds[i]
        val end = bounds[i + 1]
        require(start >= cursor && end > start && end <= duration)
        if (start > cursor && !quiet(cursor, start)) ranges += cursor to start
        ranges += start to end
        cursor = end
    }
    if (cursor < duration && !quiet(cursor, duration)) ranges += cursor to duration
    // Merge adjacent non-silent ranges before choosing cuts. This also retains speech
    // near the VAD boundaries when the detector is imperfect.
    val merged = mutableListOf<Pair<Int, Int>>()
    for ((start, end) in ranges) {
        if (merged.lastOrNull()?.second == start) merged[merged.lastIndex] = merged.last().first to end
        else merged += start to end
    }
    return buildList {
        for ((begin, end) in merged) {
            var start = begin
            while (end - start > MAX_SPAN_CS) {
                val target = start + MAX_SPAN_CS
                val stop = (target - 100..target).minBy { cs ->
                    val i = cs * FRAMES_PER_CS
                    (i until minOf(i + 2 * FRAMES_PER_CS, pcm.size)).sumOf { kotlin.math.abs(pcm[it].toInt()).toLong() }
                }
                add(start until stop)
                start = stop
            }
            if (end > start) add(start until end)
        }
    }
}

/** Detector errors must not discard a whole Qwen window. Retain the original PCM
 * and use the same bounded quiet-point splitter without VAD. Do not hide cancellation,
 * allocation failures or other fatal errors. */
internal fun qwenSpansWithFallback(
    pcm: ShortArray,
    detect: () -> IntArray,
    onDetectorFailure: (Exception) -> Unit
): List<IntRange> {
    return try {
        qwenSpans(pcm, detect())
    } catch (error: OperationCanceledException) {
        throw error
    } catch (error: java.util.concurrent.CancellationException) {
        throw error
    } catch (error: Exception) {
        onDetectorFailure(error)
        qwenSpans(pcm, intArrayOf())
    }
}

internal fun unpackQwen(archive: File, dest: File, signal: CancellationSignal) {
    // The compressed archive itself is size- and SHA-pinned. Only six named regular
    // files can be written; no links, path traversal, duplicate entries or unbounded expansion.
    val seen = mutableSetOf<String>()
    var total = 0L
    TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { tar ->
        val buffer = ByteArray(256 * 1024)
        while (true) {
            signal.throwIfCanceled()
            val entry = tar.nextTarEntry ?: break
            val name = entry.name.removePrefix("./").removePrefix("$ARCHIVE_DIR/")
            if (name !in required) continue
            require(entry.isFile && !entry.isSymbolicLink && !entry.isLink && seen.add(name))
            require(entry.size > 0 && entry.size <= MAX_EXTRACT - total)
            val output = File(dest, name)
            output.parentFile?.mkdirs()
            output.outputStream().buffered().use { out ->
                var bytes = 0L
                while (true) {
                    signal.throwIfCanceled()
                    val n = tar.read(buffer)
                    if (n < 0) break
                    bytes += n
                    require(bytes <= entry.size)
                    out.write(buffer, 0, n)
                }
                require(bytes == entry.size)
                total += bytes
            }
        }
    }
    require(seen == required) { "Incomplete Qwen model archive" }
}

internal fun openQwenSpeech(model: File, detector: File, kind: OfflineModel, signal: CancellationSignal): LocalSpeech {
    require(kind.isQwen)
    val openedAt = SystemClock.elapsedRealtime()
    val scratch = if (kind.isBundle) null else File(checkNotNull(model.parentFile), ".qwen-asr-scratch")
    // 0.6B is an official compressed archive; 1.7B is a direct verified bundle.
    // Never delete the directly installed files on close or a failed session.
    if (scratch != null) {
        if (scratch.exists() && !scratch.deleteRecursively()) throw OfflineFailure(OfflineIssue.STORAGE)
        if (model.parentFile!!.usableSpace < MAX_EXTRACT + 256 * MIB) throw OfflineFailure(OfflineIssue.STORAGE)
        check(scratch.mkdirs())
    }
    val weights = scratch ?: model
    var recognizer: OfflineRecognizer? = null
    var vad = 0L
    try {
        if (scratch != null) {
            model.inputStream().use { copyVerifiedWeight(kind.spec, it, null, signal) {} }
            unpackQwen(model, scratch, signal)
        } else {
            for (asset in kind.assets) File(weights, asset.name).inputStream().use {
                copyVerifiedWeight(asset.spec, it, null, signal) {}
            }
        }
        detector.inputStream().use { copyVerifiedWeight(OfflineModel.SILERO_VAD.spec, it, null, signal) {} }
        signal.throwIfCanceled()
        val active = OfflineRecognizer(config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                qwen3Asr = OfflineQwen3AsrModelConfig(
                    convFrontend = File(weights, "conv_frontend.onnx").absolutePath,
                    encoder = File(weights, "encoder.int8.onnx").absolutePath,
                    decoder = File(weights, "decoder.int8.onnx").absolutePath,
                    tokenizer = File(weights, "tokenizer").absolutePath,
                    maxTotalLen = if (kind.isBundle) 768 else 512, maxNewTokens = if (kind.isBundle) 256 else 128
                ), numThreads = 3, provider = "cpu"
            )
        ))
        recognizer = active
        WhisperJni.ensureLoaded()
        vad = WhisperJni.create()
        val handle = vad
        signal.setOnCancelListener { WhisperJni.cancel(handle) }
        signal.throwIfCanceled()
        DiagLog.log("local-inference", "asr loaded model=${kind.id}; ms=${SystemClock.elapsedRealtime() - openedAt}; sampledPssKb=${runCatching { Debug.getPss() }.getOrDefault(-1L)}")
        return object : LocalSpeech {
            private var decodedWindows = 0
            private var detectorUnavailable = false
            private var firstDecode = true
            override fun decode(pcm: ShortArray, language: String, prompt: String, fast: Boolean, progress: WhisperProgress): SpeechResult {
                val began = SystemClock.elapsedRealtime()
                val name = qwenSourceNames[language] ?: throw OfflineFailure(OfflineIssue.LANGUAGE)
                signal.throwIfCanceled()
                if (firstDecode) DiagLog.log("local-inference", "asr first window model=${kind.id}; inputFrames=${pcm.size}; sampledPssKb=${runCatching { Debug.getPss() }.getOrDefault(-1L)}")
                val spans = qwenSpansWithFallback(pcm, detect = {
                    if (detectorUnavailable) intArrayOf()
                    else WhisperJni.speechBounds(handle, pcm, detector.absolutePath.encodeToByteArray())
                }, onDetectorFailure = { error ->
                    signal.throwIfCanceled()
                    detectorUnavailable = true
                    DiagLog.log("local-inference", "asr VAD unavailable model=${kind.id}; using bounded original PCM", error)
                })
                signal.throwIfCanceled()
                if (firstDecode) DiagLog.log("local-inference", "asr first window spans=${spans.size}; vadFallback=$detectorUnavailable; model=${kind.id}")
                firstDecode = false
                val segments = mutableListOf<SpeechSegment>()
                for ((i, span) in spans.withIndex()) {
                    signal.throwIfCanceled()
                    val begin = span.first * FRAMES_PER_CS
                    val end = (span.last + 1) * FRAMES_PER_CS
                    val stream = active.createStream()
                    try {
                        stream.setOption("language", name)
                        stream.acceptWaveform(FloatArray(end - begin) { pcm[begin + it] / 32768f }, SAMPLE_RATE)
                        active.decode(stream)
                        signal.throwIfCanceled()
                        val text = active.getResult(stream).text.trim()
                        if (text.isNotBlank()) segments += SpeechSegment(span.first.toLong(), span.last.toLong() + 1, text)
                    } catch (error: Exception) {
                        signal.throwIfCanceled()
                        DiagLog.log("local-inference", "asr decoder failed model=${kind.id}; spanIndex=$i; inputFrames=${end - begin}; sampledPssKb=${runCatching { Debug.getPss() }.getOrDefault(-1L)}", error)
                        throw error
                    } finally { stream.release() }
                    progress.update((i + 1) * 100 / spans.size)
                }
                if (segments.isNotEmpty()) {
                    decodedWindows++
                    if (decodedWindows == 1 || decodedWindows % 25 == 0) DiagLog.log("local-inference",
                        "asr model=${kind.id}; fresh=$decodedWindows; spans=${segments.size}; inputFrames=${pcm.size}; ms=${SystemClock.elapsedRealtime() - began}; sampledPssKb=${runCatching { Debug.getPss() }.getOrDefault(-1L)}")
                }
                return SpeechResult(language, segments)
            }
            override fun close() {
                signal.setOnCancelListener(null)
                try { active.release() } finally {
                    try { WhisperJni.destroy(handle) } finally { scratch?.deleteRecursively() }
                }
            }
        }
    } catch (error: Throwable) {
        signal.setOnCancelListener(null)
        try { recognizer?.release() } finally {
            try { if (vad != 0L) WhisperJni.destroy(vad) } finally { scratch?.deleteRecursively() }
        }
        throw error
    }
}
