package com.ahcrazy.video2.core.net

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.model.TranslatorProvider
import com.ahcrazy.video2.core.util.CloudSpeed
import com.ahcrazy.video2.core.util.RateLimitException
import com.ahcrazy.video2.core.util.TranslationContext
import com.ahcrazy.video2.core.util.TranslationPrompts
import com.ahcrazy.video2.core.util.SubtitleText
import com.ahcrazy.video2.data.AppSettings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * One OpenAI-compatible chat client drives Gemini/Groq/Cerebras/SambaNova/NVIDIA/Cohere/Z.ai/OpenRouter —
 * exactly like the iOS providers, which are all /chat/completions under the hood.
 */
class ChatClient(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()) {

    data class Endpoint(val baseUrl: String, val defaultModel: String)
    companion object {
        val endpoints = mapOf(
            "gemini" to Endpoint("https://generativelanguage.googleapis.com/v1beta/openai", "gemini-3.8-flash"),
            "groq" to Endpoint("https://api.groq.com/openai/v1", "openai/gpt-oss-120b"),
            "cerebras" to Endpoint("https://api.cerebras.ai/v1", "llama-3.3-70b"),
            "sambanova" to Endpoint("https://api.sambanova.ai/v1", "DeepSeek-V3.2"),
            "nvidia" to Endpoint("https://integrate.api.nvidia.com/v1", "nvidia/nemotron-3-super-120b-a12b"),
            "cohere" to Endpoint("https://api.cohere.ai/compatibility/v1", "command-a-03-2025"),
            "zai" to Endpoint("https://api.z.ai/api/paas/v4", "glm-4.7-flash"),
            "openrouter" to Endpoint("https://openrouter.ai/api/v1", "openai/gpt-oss-120b:free"),
            "siliconflow" to Endpoint("https://api.siliconflow.cn/v1", "FunAudioLLM/SenseVoiceSmall")
        )
    }

    fun chat(providerId: String, apiKey: String, system: String, user: String, model: String? = null,
             usage: ModelUsage? = null, cooldowns: ModelCooldowns = ModelCooldowns.shared): String {
        val ep = endpoints[providerId] ?: throw IllegalStateException("مزود غير معروف: $providerId")
        // A model the caller chose is the only one tried; otherwise walk the provider's chain.
        val models = if (model != null) listOf(model) else ModelChain.modelsFor(providerId, ep.defaultModel)
        val candidates = cooldowns.available(models.map { "$providerId/$it" }).map { it.removePrefix("$providerId/") }
        var failure = ""
        for ((n, name) in candidates.withIndex()) {
            val last = n == candidates.lastIndex
            val body = JSONObject().apply {
                put("model", name)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", system))
                    put(JSONObject().put("role", "user").put("content", user))
                })
                put("temperature", 0.2)
            }
            val req = Request.Builder().url("${ep.baseUrl}/chat/completions")
                .header("Authorization", "Bearer $apiKey")
                .post(body.toString().toRequestBody("application/json".toMediaType())).build()
            val attempt = {
                http.newCall(req).execute().use { res ->
                    val text = res.body?.string().orEmpty()
                    if (res.isSuccessful) return@use JSONObject(text).getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").getString("content")
                    failure = "HTTP ${res.code}: ${text.take(200)}"
                    when (ModelChain.classify(res.code)) {
                        FailoverAction.COOL_DOWN_AND_NEXT ->
                            throw RateLimitException(failure, CloudSpeed.retryAfterMs(res.header("Retry-After")))
                        FailoverAction.STOP -> throw IllegalStateException(failure)
                        FailoverAction.NEXT_MODEL -> null
                    }
                }
            }
            try {
                // Wait and retry only on the last model; otherwise switch to the next model at once.
                val reply = if (last) CloudSpeed.retryRateLimit { attempt() } else attempt()
                if (reply != null) { usage?.used(providerId, name); return reply }
            } catch (e: RateLimitException) {
                cooldowns.coolDown("$providerId/$name", e.retryAfterMs)
                failure = e.message ?: failure
                if (last) throw e
            }
            usage?.switched()
        }
        throw IllegalStateException(failure)
    }

    /** Live free-model list for OpenRouter (public — mirrors iOS behaviour). */
    fun openRouterFreeModels(): List<String> = runCatching {
        val req = Request.Builder().url("https://openrouter.ai/api/v1/models").build()
        http.newCall(req).execute().use { res ->
            val arr = JSONObject(res.body!!.string()).getJSONArray("data")
            (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }.filter { it.endsWith(":free") }
        }
    }.getOrDefault(emptyList())
}

/** The reply could not be matched line by line to the subtitles that were sent. */
class AlignmentException : IllegalStateException("رد المترجم ناقص أو سطوره مش مظبوطة")

/** Contextual batch translation with automatic failover — port of TranslateService. */
class TranslateClient(private val settings: AppSettings, private val chat: ChatClient = ChatClient()) {
    private val http = OkHttpClient()

    fun translateBatch(cues: List<SubCue>, source: SubLang, target: SubLang, preferred: TranslatorProvider,
                       context: TranslationContext = TranslationContext(), allowKeyless: Boolean = true,
                       usage: ModelUsage? = null): List<String> {
        val order = if (preferred == TranslatorProvider.AUTO) TranslatorProvider.failoverOrder
            else listOf(preferred) + TranslatorProvider.failoverOrder.filter { it != preferred }
        var last: Exception? = null
        var misaligned = false
        val usable = order.filter { it.supportedOnAndroid &&
            if (it.keyId == null) allowKeyless || it != TranslatorProvider.MYMEMORY else settings.hasKey(it.id) }
        for (p in usable) {
            try { return translateWith(p, cues, source, target, context, usage) }
            catch (e: AlignmentException) { misaligned = true; last = e }
            catch (e: Exception) { last = e }
        }
        // Lets the caller retry with a smaller batch.
        if (misaligned) throw AlignmentException()
        throw last ?: IllegalStateException("كل مزودي الترجمة فشلوا")
    }

    private fun translateWith(p: TranslatorProvider, cues: List<SubCue>, source: SubLang, target: SubLang,
                              context: TranslationContext, usage: ModelUsage?): List<String> {
        if (p == TranslatorProvider.MYMEMORY) return myMemory(cues, source, target).also { usage?.used("mymemory", "free") }
        val key = settings.getKey(p.id) ?: throw IllegalStateException("مفتاح ${p.titleAr} غير محفوظ")
        val out = chat.chat(p.id, key,
            system = TranslationPrompts.translatorSystem(target.englishName,
                source.takeUnless { it == SubLang.AUTO }?.englishName, context),
            user = SubtitleText.numbered(cues.map { it.original }), usage = usage)
        return SubtitleText.parseNumbered(out, cues.size) ?: throw AlignmentException()
    }

    /** MyMemory — no key at all, the always-available last resort (5K words/day). */
    private fun myMemory(cues: List<SubCue>, source: SubLang, target: SubLang): List<String> {
        val from = source.bcp47 ?: "Autodetect"
        return cues.map { cue ->
            val q = java.net.URLEncoder.encode(cue.original, "UTF-8")
            val url = "https://api.mymemory.translated.net/get?q=$q&langpair=$from%7C${target.code}"
            http.newCall(Request.Builder().url(url).build()).execute().use { res ->
                val json = JSONObject(res.body?.string().orEmpty())
                if (!res.isSuccessful || json.optInt("responseStatus") != 200)
                    throw IllegalStateException("MyMemory: " + json.optString("responseDetails", "HTTP ${res.code}").take(160))
                json.getJSONObject("responseData").getString("translatedText")
            }
        }
    }
}

/** Groq Whisper transcription (multipart) — the fast path of STTService. */
class SttClient(private val settings: AppSettings, private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS).build()) {

    fun transcribeGroq(audio: File, langCode: String?): List<SubCue> =
        CloudSpeed.retryRateLimit { requestGroq(audio, langCode) }

    private fun requestGroq(audio: File, langCode: String?): List<SubCue> {
        val key = settings.getKey("groq") ?: throw IllegalStateException("مفتاح Groq غير محفوظ")
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", audio.name, audio.asRequestBody("audio/m4a".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("response_format", "verbose_json")
            .apply { if (!langCode.isNullOrBlank() && langCode != "auto") addFormDataPart("language", langCode) }
            .build()
        val req = Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer $key").post(body).build()
        http.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (res.code == 429 || res.code == 503) throw RateLimitException("Groq STT HTTP ${res.code}: ${text.take(200)}",
                CloudSpeed.retryAfterMs(res.header("Retry-After")))
            if (!res.isSuccessful) throw IllegalStateException("Groq STT HTTP ${res.code}: ${text.take(200)}")
            val segs = JSONObject(text).optJSONArray("segments") ?: return emptyList()
            return (0 until segs.length()).map { i ->
                val s = segs.getJSONObject(i)
                SubCue(i, s.optDouble("start"), s.optDouble("end"), original = s.optString("text").trim())
            }
        }
    }
}
