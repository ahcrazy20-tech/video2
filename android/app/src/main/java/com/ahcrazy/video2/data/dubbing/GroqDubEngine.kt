package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.groqSpeechText
import com.ahcrazy.video2.core.dubbing.groqVoiceFor
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.canonicalWav
import com.ahcrazy.video2.core.dubbing.groqChunks
import com.ahcrazy.video2.core.dubbing.isMostlyArabic
import com.ahcrazy.video2.core.dubbing.monoPcm16Header
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import com.ahcrazy.video2.core.media.retryAfterMillis
import com.ahcrazy.video2.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val GROQ_SPEECH = "https://api.groq.com/openai/v1/audio/speech"
private const val MAX_GROQ_AUDIO = 24L * 1024 * 1024
private const val GROQ_PACE_MS = 4_500L
private const val GROQ_MAX_WAIT_MS = 90_000L
private const val GROQ_RETRIES = 3

internal val groqDubHttp by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()
}

// Not a data class: the key must never appear in a generated toString().
internal class GroqDubConfig private constructor(private val key: String) {
    fun request(model: String, voice: String, text: String): Request {
        val body = JSONObject().put("model", model).put("input", text).put("voice", voice).put("response_format", "wav")
        return Request.Builder().url(GROQ_SPEECH).header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
    }

    companion object {
        fun from(key: String?): GroqDubConfig? =
            key?.trim()?.takeIf { it.length in 8..512 && it.all { c -> c in '!'..'~' } }?.let(::GroqDubConfig)
    }
}

internal suspend fun loadGroqDubConfig(settings: AppSettings): GroqDubConfig? = withContext(Dispatchers.IO) {
    try { GroqDubConfig.from(settings.getKey("groq")) }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }
}

/** Takes over speech when Gemini is out of quota on every key. Lines already generated are kept as they are. */
internal class GroqSpeechFallback(private val engine: GroqDubEngine, private val onSwitch: suspend () -> Unit = {}) : GeminiSpeechFallback {
    final override var active: Boolean = false
        private set

    override suspend fun activate() {
        if (active) return
        active = true
        onSwitch()
    }

    override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
        val text = groqSpeechText(line.text)
        val (model, voice) = groqVoiceFor(direction, line.number, isMostlyArabic(text))
        return engine.synthesize(model, voice, text, line.number, output)
    }
}

/** Free Groq Orpheus voices. Paced like Gemini, waits out short rate limits, never logs the key. */
internal class GroqDubEngine(private val config: GroqDubConfig, private val http: Call.Factory = groqDubHttp,
                             private val pause: suspend (Long) -> Unit = { delay(it) },
                             private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
                             private val waiting: suspend (Int) -> Unit = {}) {
    private var last: Long? = null

    /** Writes one WAV to [output]. Long lines are sent in pieces and joined, in order. */
    suspend fun synthesize(model: String, voice: String, text: String, line: Int, output: File): SpeechPcmHint {
        val pieces = groqChunks(text)
        if (pieces.isEmpty()) throw DubFailure(DubIssue.SYNTHESIS, line)
        val dir = output.absoluteFile.parentFile
        // Whatever the server sends (streaming WAV headers, stereo, even MP3) is turned into a clean mono WAV here, so
        // a quirk of its header can't make the rest of the pipeline reject the line.
        val wavs = pieces.map { toCleanWav(speak(model, voice, it, line), dir, line) }
        currentCoroutineContext().ensureActive()
        if (wavs.size == 1) { output.writeBytes(wavs[0]); return SpeechPcmHint.HEADER }
        joinWavs(wavs, output, line)
        return SpeechPcmHint.HEADER
    }

    private suspend fun speak(model: String, voice: String, text: String, line: Int): ByteArray {
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            last?.let { val wait = GROQ_PACE_MS - (clock() - it); if (wait > 0) pause(wait) }
            last = clock()
            try { return fetch(config.request(model, voice, text), line) }
            catch (e: GroqRetry) {
                if (attempt >= GROQ_RETRIES || e.waitMs > GROQ_MAX_WAIT_MS) throw DubFailure(e.issue, line)
                val wait = (e.waitMs * (1 + attempt / 2.0)).toLong()
                waiting(((wait + 999) / 1000).toInt())
                pause(wait)
                waiting(0)
                attempt++
            }
        }
    }

    private class GroqRetry(val issue: DubIssue, val waitMs: Long) : Exception()

    private suspend fun fetch(request: Request, line: Int): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(DubFailure(DubIssue.GROQ_NETWORK, line))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use { read(it, line) }
                    continuation.resume(bytes)
                } catch (e: DubFailure) { continuation.resumeWithException(e) }
                catch (e: GroqRetry) { continuation.resumeWithException(e) }
                catch (_: IOException) { continuation.resumeWithException(DubFailure(DubIssue.GROQ_NETWORK, line)) }
            }
        })
    }

    private fun read(response: Response, line: Int): ByteArray {
        if (response.code == 200) {
            val body = response.body ?: throw DubFailure(DubIssue.AUDIO_FORMAT, line)
            val source = body.source()
            if (body.contentLength() > MAX_GROQ_AUDIO || source.request(MAX_GROQ_AUDIO + 1)) throw DubFailure(DubIssue.AUDIO_FORMAT, line)
            return source.readByteArray()
        }
        val detail = try { response.body?.source()?.let { if (it.request(16 * 1024)) it.readUtf8(16 * 1024) else it.readUtf8() }.orEmpty() }
            catch (_: IOException) { "" }
        when (response.code) {
            401, 403 -> throw DubFailure(DubIssue.GROQ_AUTH, line)
            400, 404, 422 -> throw DubFailure(if (detail.contains("terms", true)) DubIssue.GROQ_TERMS else DubIssue.GROQ_SERVICE, line)
            429 -> {
                val wait = retryAfterMillis(response.header("Retry-After")) ?: 30_000L
                throw GroqRetry(DubIssue.GROQ_LIMIT, wait.coerceAtLeast(2_000L))
            }
            500, 502, 503, 504 -> throw GroqRetry(DubIssue.GROQ_SERVICE, 5_000L)
            else -> throw DubFailure(DubIssue.GROQ_SERVICE, line)
        }
    }

    private fun joinWavs(wavs: List<ByteArray>, output: File, line: Int) {
        val parts = wavs.mapIndexed { i, bytes ->
            val file = File.createTempFile("kadr-groq-$i-", ".wav", output.absoluteFile.parentFile)
            try { file.writeBytes(bytes); readSpeechWav(file) } catch (e: DubFailure) { throw DubFailure(e.issue, line) } finally { file.delete() }
        }
        val rate = parts.first().rate
        if (parts.any { it.rate != rate }) throw DubFailure(DubIssue.AUDIO_FORMAT, line)
        val total = parts.sumOf { it.samples.size }
        val buffer = ByteBuffer.allocate(total * 2).order(ByteOrder.LITTLE_ENDIAN)
        parts.forEach { part -> part.samples.forEach(buffer::putShort) }
        output.outputStream().use { it.write(monoPcm16Header(rate, total * 2L)); it.write(buffer.array()) }
    }
}

private fun toCleanWav(bytes: ByteArray, dir: File, line: Int): ByteArray =
    canonicalWav(bytes) ?: try { mp3ToWav(bytes, dir) } catch (e: DubFailure) { throw DubFailure(e.issue, line) }
    catch (_: Exception) { throw DubFailure(DubIssue.AUDIO_FORMAT, line) }
