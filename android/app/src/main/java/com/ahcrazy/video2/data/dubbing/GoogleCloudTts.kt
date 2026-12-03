package com.ahcrazy.video2.data.dubbing

import android.util.Base64
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.groqSpeechText
import com.ahcrazy.video2.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/*
 * Google Cloud Text-to-Speech over its REST API with a plain API key (settings id "googletts"). Standard voices have a
 * monthly free allowance on Google's side (it needs a Cloud project with billing enabled; usage inside the free
 * allowance is not charged). It takes the load off Gemini TTS, whose free quota is tiny. Male stays male and female
 * stays female; further speakers of one gender differ by pitch.
 */
private const val GOOGLE_TTS_URL = "https://texttospeech.googleapis.com/v1/text:synthesize"
private val semitones = doubleArrayOf(0.0, -2.0, 2.0, -4.0, 4.0)

internal val googleTtsHttp by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build()
}

/** Not a data class: the key must never appear in a generated toString(). */
internal class GoogleTtsConfig private constructor(private val key: String) {
    /** More keys of the same service; used one after another when this one is limited or refused. */
    var spares: List<GoogleTtsConfig> = emptyList()
        private set
    val tag: String get() = com.ahcrazy.video2.core.net.ChatClient.keyTag(key)
    fun request(body: JSONObject): Request =
        Request.Builder().url(GOOGLE_TTS_URL).header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()

    companion object {
        fun from(key: String?): GoogleTtsConfig? =
            key?.trim()?.takeIf { it.length in 20..256 && it.all { c -> c in '!'..'~' } }?.let(::GoogleTtsConfig)

        fun fromKeys(keys: List<String>): GoogleTtsConfig? {
            val all = keys.mapNotNull(::from)
            return all.firstOrNull()?.also { it.spares = all.drop(1) }
        }
    }
}

internal suspend fun loadGoogleTtsConfig(settings: AppSettings): GoogleTtsConfig? = withContext(Dispatchers.IO) {
    try { GoogleTtsConfig.fromKeys(settings.getKeys("googletts")) }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }
}

/** Google language code for a language [edgeLanguageOf] found, or null when Google has no standard voice for it. */
internal fun googleLocaleFor(language: String): String? = when (language) {
    "ar" -> "ar-XA"; "en" -> "en-US"; "fr" -> "fr-FR"; "es" -> "es-ES"; "de" -> "de-DE"; "it" -> "it-IT"; "pt" -> "pt-BR"
    "tr" -> "tr-TR"; "ru" -> "ru-RU"; "hi" -> "hi-IN"; "ja" -> "ja-JP"; "ko" -> "ko-KR"; "zh" -> "cmn-CN"; "id" -> "id-ID"
    "ur" -> "ur-IN"
    else -> null
}

/** The request body for one line: language, gender, and a pitch that keeps same-gender speakers apart. */
internal fun googleTtsBody(text: String, locale: String, feminine: Boolean, index: Int): JSONObject = JSONObject()
    .put("input", JSONObject().put("text", text))
    .put("voice", JSONObject().put("languageCode", locale).put("ssmlGender", if (feminine) "FEMALE" else "MALE"))
    .put("audioConfig", JSONObject().put("audioEncoding", "LINEAR16").put("sampleRateHertz", 24000)
        .put("pitch", semitones[index % semitones.size]))

private class GoogleKeyFailure(message: String) : IllegalStateException(message)
private val googleKeyResting = java.util.concurrent.ConcurrentHashMap<String, Long>()

internal class GoogleCloudSpeechFallback(private val config: GoogleTtsConfig, private val http: OkHttpClient = googleTtsHttp,
                                         private val onSwitch: suspend () -> Unit = {}) : GeminiSpeechFallback {
    override var active: Boolean = false
        private set

    override suspend fun activate() {
        if (active) return
        active = true
        onSwitch()
    }

    override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
        val text = groqSpeechText(line.text)
        if (text.isBlank()) throw DubFailure(DubIssue.SYNTHESIS, line.number)
        val locale = googleLocaleFor(edgeLanguageOf(text)) ?: throw DubFailure(DubIssue.SYNTHESIS, line.number)
        val speaker = direction.matches.getValue(line.number).speaker
        val character = direction.cast.first { it.id == speaker }
        val feminine = character.preset.register == GeminiRegister.FEMININE
        val sameGender = direction.cast.filter { (it.preset.register == GeminiRegister.FEMININE) == feminine }.map { it.id }.sorted()
        val body = googleTtsBody(text, locale, feminine, sameGender.indexOf(speaker).coerceAtLeast(0))
        val wav = withContext(Dispatchers.IO) {
            val all = (listOf(config) + config.spares).sortedBy { if (googleKeyResting[it.tag].let { t -> t != null && t > System.currentTimeMillis() }) 1 else 0 }
            var failure: Exception? = null
            for (c in all) {
                try {
                    return@withContext http.newCall(c.request(body)).execute().use { res ->
                        val raw = res.body?.string().orEmpty()
                        // Never put the response body in the message verbatim: it can echo request details. The status is enough.
                        if (!res.isSuccessful) {
                            // A limited, out-of-quota or refused key rests so the next line starts with another key.
                            if (res.code in setOf(401, 403, 429) || res.code >= 500)
                                googleKeyResting[c.tag] = System.currentTimeMillis() + if (res.code == 429 || res.code >= 500) 60_000L else 15 * 60_000L
                            throw GoogleKeyFailure("Google TTS HTTP ${res.code}")
                        }
                        Base64.decode(JSONObject(raw).getString("audioContent"), Base64.DEFAULT)
                    }
                } catch (e: GoogleKeyFailure) { failure = e }
            }
            throw failure ?: IllegalStateException("Google TTS failed")
        }
        output.writeBytes(wav)
        return SpeechPcmHint.HEADER
    }
}

/** Tries each engine in order; the first that speaks the line wins. The names label the failures in the on-screen notes. */
internal class OrderedSpeechFallback(private val engines: List<Pair<String, GeminiSpeechFallback>>) : GeminiSpeechFallback {
    override val active: Boolean get() = engines.any { it.second.active }
    override var lastEngine: String? = null
        private set
    private var preferred: String? = null
    override suspend fun activate() { engines.firstOrNull()?.second?.activate() }
    override fun prefer(engine: String?) { preferred = engine }

    override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
        val failures = mutableListOf<String>()
        // The engine that spoke this speaker's earlier lines goes first, so one speaker keeps one voice.
        val order = engines.sortedBy { if (it.first == preferred) 0 else 1 }
        for ((name, engine) in order) {
            try {
                engine.activate()
                return engine.synthesize(line, direction, output).also { lastEngine = name }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failures += "$name: ${describeEngineFailure(e)}" }
        }
        throw EngineChainFailure(failures.joinToString("; ").ifBlank { "no engine" })
    }
}
