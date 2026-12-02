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
import com.ahcrazy.video2.data.GeminiAttempt
import com.ahcrazy.video2.data.GeminiTranslateRouter
import com.ahcrazy.video2.data.GeminiTranslateEvent
import com.ahcrazy.video2.data.GeminiUnavailableException
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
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
    /** Every model of the chain failed for a reason that may pass; [retryAfterMs] comes from Retry-After. */
    class TransientChatException(message: String, val retryAfterMs: Long?) : IllegalStateException(message)
    companion object {
        /** Pauses before extra passes over the model chain. */
        val ROUND_WAITS_MS = longArrayOf(5_000L, 15_000L, 30_000L)
        fun isQuotaExhausted(text: String) = text.contains("PerDay", true) || text.contains("limit: 0") || text.contains("billing", true)
        val endpoints = mapOf(
            "gemini" to Endpoint("https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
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

    /**
     * A temporary failure (429 per-minute limit, 503, 5xx, network blip) must not make the caller drop the
     * whole batch and fail over to another provider: after every model of the chain was tried, wait with
     * backoff and walk the chain again a few times. A daily quota (it never recovers by waiting) is not retried.
     */
    fun chat(providerId: String, apiKey: String, system: String, user: String, model: String? = null,
             usage: ModelUsage? = null, cooldowns: ModelCooldowns = ModelCooldowns.shared,
             sleep: (Long) -> Unit = Thread::sleep): String {
        var round = 0
        while (true) {
            try {
                return chatRound(providerId, apiKey, system, user, model, usage, cooldowns)
            } catch (e: TransientChatException) {
                if (round >= ROUND_WAITS_MS.size) throw e
                val wait = maxOf(ROUND_WAITS_MS[round], e.retryAfterMs ?: 0L).coerceAtMost(45_000L)
                round++
                sleep(wait)
            }
        }
    }

    private fun chatRound(providerId: String, apiKey: String, system: String, user: String, model: String?,
                          usage: ModelUsage?, cooldowns: ModelCooldowns): String {
        val ep = endpoints[providerId] ?: throw IllegalStateException("مزود غير معروف: $providerId")
        // A model the caller chose is the only one tried; otherwise walk the provider's chain.
        val models = if (model != null) listOf(model) else ModelChain.modelsFor(providerId, ep.defaultModel)
        val candidates = cooldowns.available(models.map { "$providerId/$it" }).map { it.removePrefix("$providerId/") }
        var failure = ""
        var transient = false
        var retryAfter: Long? = null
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
                    if ((res.code == 429 || res.code >= 500) && !isQuotaExhausted(text)) {
                        transient = true
                        retryAfter = CloudSpeed.retryAfterMs(res.header("Retry-After"))
                    }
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
                if (last && !transient) throw e
            } catch (e: java.io.IOException) { // network blip: another model or a later pass may work
                failure = e.message ?: "network error"
                transient = true
            }
            usage?.switched()
        }
        if (transient) throw TransientChatException(failure, retryAfter)
        throw IllegalStateException(failure)
    }

    /** One request to Gemini's OpenAI-compatible endpoint with no retrying: the router decides what a failure means. */
    internal fun geminiAttempt(apiKey: String, model: String, system: String, user: String): GeminiAttempt {
        val body = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
            put("temperature", 0.2)
        }
        val req = Request.Builder().url("${endpoints.getValue("gemini").baseUrl}/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return try {
            http.newCall(req).execute().use { res ->
                val text = res.body?.string().orEmpty()
                if (res.isSuccessful) {
                    val reply = runCatching { JSONObject(text).getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").getString("content") }.getOrNull()
                    // An empty or malformed 200 is treated like a hiccup, not a translation.
                    if (reply.isNullOrBlank()) GeminiAttempt.Error(0, "empty reply") else GeminiAttempt.Text(reply)
                } else GeminiAttempt.Error(res.code, text.take(4000), com.ahcrazy.video2.core.media.retryAfterMillis(res.header("Retry-After")))
            }
        } catch (e: java.io.IOException) { GeminiAttempt.Error(0, e.message.orEmpty()) }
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

    /**
     * A router over every saved Gemini key (main + backups) for one translation job. Keys that hit a daily limit are
     * remembered in [health] (by slot and a short digest of the key, never the key) so a restart doesn't hit them again.
     */
    internal fun geminiRouter(health: android.content.SharedPreferences?, check: () -> Unit = {},
                              models: List<String> = ModelChain.modelsFor("gemini", "gemini-2.5-flash"),
                              paceMs: Long = com.ahcrazy.video2.data.GEMINI_TRANSLATE_PACE_MS,
                              stage: UsageStage = UsageStage.TRANSLATE,
                              onEvent: (GeminiTranslateEvent) -> Unit = {}): GeminiTranslateRouter {
        val keys = AppSettings.geminiSlots.mapNotNull { slot -> settings.getKey(slot)?.let { slot to it } }.distinctBy { it.second }
        val slots = keys.map { (slot, key) -> "$slot-" + java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray()).take(4).joinToString("") { "%02x".format(it) } }
        val pool = GeminiKeyPool(slots, health?.all?.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }?.toMap().orEmpty(),
            persist = { state -> health?.edit()?.clear()?.apply { state.forEach { (k, v) -> putLong(k, v) } }?.apply() })
        return GeminiTranslateRouter(keys.map { it.second }, models, pool, paceMs = paceMs,
            check = check, onEvent = onEvent, stage = stage, send = chat::geminiAttempt)
    }

    fun translateBatch(cues: List<SubCue>, source: SubLang, target: SubLang, preferred: TranslatorProvider,
                       context: TranslationContext = TranslationContext(), allowKeyless: Boolean = true,
                       usage: ModelUsage? = null, gemini: GeminiTranslateRouter? = null): List<String> {
        val order = if (preferred == TranslatorProvider.AUTO) TranslatorProvider.failoverOrder
            else listOf(preferred) + TranslatorProvider.failoverOrder.filter { it != preferred }
        var last: Exception? = null
        var misaligned = false
        val usable = order.filter { it.supportedOnAndroid &&
            if (it.keyId == null) allowKeyless || it != TranslatorProvider.MYMEMORY else settings.hasKey(it.id) }
        for (p in usable) {
            try {
                if (p == TranslatorProvider.GEMINI && gemini != null && gemini.hasKeys)
                    return translateWithGemini(gemini, cues, source, target, context, usage)
                return translateWith(p, cues, source, target, context, usage)
            }
            // Gemini keeps the batch: a misaligned reply is retried by the caller in smaller halves, not handed to Groq.
            catch (e: AlignmentException) { if (p == TranslatorProvider.GEMINI && gemini != null && cues.size > 1) throw e; misaligned = true; last = e }
            // Gemini is only overloaded/unreachable after many waits: stop here (progress is saved) instead of spilling to Groq.
            catch (e: GeminiUnavailableException) { throw e }
            catch (e: Exception) { last = e }
        }
        // Lets the caller retry with a smaller batch.
        if (misaligned) throw AlignmentException()
        throw last ?: IllegalStateException("كل مزودي الترجمة فشلوا")
    }

    private fun translateWithGemini(router: GeminiTranslateRouter, cues: List<SubCue>, source: SubLang, target: SubLang,
                                    context: TranslationContext, usage: ModelUsage?): List<String> {
        val out = router.run(
            TranslationPrompts.translatorSystem(target.englishName, source.takeUnless { it == SubLang.AUTO }?.englishName, context),
            SubtitleText.numbered(cues.map { it.original }))
        usage?.used("gemini", out.model)
        return SubtitleText.parseNumbered(out.text, cues.size) ?: throw AlignmentException()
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

/** Speech-to-text: Groq Whisper, Deepgram Nova-3 and AssemblyAI, tried in order with automatic failover. */
class SttClient(private val settings: AppSettings, private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS).build()) {

    companion object {
        val DEEPGRAM_MODELS = listOf("nova-3", "nova-2")
        val ASSEMBLY_MODELS = listOf("universal-3-5-pro", "universal-2")
        /** Providers that can transcribe, best first. */
        val autoOrder = listOf("groq", "deepgram", "assemblyai")

        /** [preferred] first (when it has a key), then the other providers that have a key. */
        fun order(preferred: String, hasKey: (String) -> Boolean): List<String> {
            val rest = autoOrder.filter { it != preferred }
            val all = if (preferred in autoOrder) listOf(preferred) + rest else autoOrder
            return all.filter(hasKey).ifEmpty { listOf(if (preferred in autoOrder) preferred else "groq") }
        }

        /** Deepgram utterances → cues (seconds). */
        fun parseDeepgram(json: JSONObject): List<SubCue> {
            val results = json.optJSONObject("results") ?: return emptyList()
            val utt = results.optJSONArray("utterances")
            if (utt != null && utt.length() > 0) return (0 until utt.length()).map { i ->
                val u = utt.getJSONObject(i)
                SubCue(i, u.optDouble("start"), u.optDouble("end"), original = u.optString("transcript").trim())
            }
            val alt = results.optJSONArray("channels")?.optJSONObject(0)?.optJSONArray("alternatives")?.optJSONObject(0)
                ?: return emptyList()
            val text = alt.optString("transcript").trim()
            if (text.isEmpty()) return emptyList()
            val words = alt.optJSONArray("words")
            val end = words?.optJSONObject((words.length() - 1).coerceAtLeast(0))?.optDouble("end") ?: 0.0
            return listOf(SubCue(0, 0.0, end, original = text))
        }

        /** AssemblyAI /sentences reply (milliseconds) → cues (seconds). */
        fun parseAssemblySentences(json: JSONObject): List<SubCue> {
            val arr = json.optJSONArray("sentences") ?: return emptyList()
            return (0 until arr.length()).map { i ->
                val s = arr.getJSONObject(i)
                SubCue(i, s.optDouble("start") / 1000.0, s.optDouble("end") / 1000.0, original = s.optString("text").trim())
            }
        }
    }

    /** Walks the providers in [order]; the first one that works wins. Rate limits and errors move to the next. */
    fun transcribe(order: List<String>, audio: File, langCode: String?, used: (String) -> Unit = {},
                   checkCancelled: () -> Unit = {}): List<SubCue> {
        var last: Exception? = null
        for (id in order) {
            try {
                val cues = when (id) {
                    "deepgram" -> transcribeDeepgram(audio, langCode)
                    "assemblyai" -> transcribeAssembly(audio, langCode, checkCancelled)
                    else -> transcribeGroq(audio, langCode)
                }
                used(id)
                return cues
            } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
            catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException("مفيش مزود تفريغ")
    }

    private fun lang(langCode: String?) = langCode?.takeIf { it.isNotBlank() && it != "auto" }

    fun transcribeDeepgram(audio: File, langCode: String?): List<SubCue> {
        val key = settings.getKey("deepgram") ?: throw IllegalStateException("مفتاح Deepgram غير محفوظ")
        var failure: Exception? = null
        for (model in DEEPGRAM_MODELS) {
            val l = lang(langCode)
            val url = "https://api.deepgram.com/v1/listen?model=$model&smart_format=true&utterances=true" +
                if (l != null) "&language=$l" else "&detect_language=true"
            val req = Request.Builder().url(url).header("Authorization", "Token $key")
                .post(audio.asRequestBody("audio/mp4".toMediaType())).build()
            try {
                return CloudSpeed.retryRateLimit {
                    http.newCall(req).execute().use { res ->
                        val text = res.body?.string().orEmpty()
                        if (res.code == 429 || res.code == 503) throw RateLimitException("Deepgram HTTP ${res.code}: ${text.take(200)}",
                            CloudSpeed.retryAfterMs(res.header("Retry-After")))
                        if (!res.isSuccessful) throw IllegalStateException("Deepgram HTTP ${res.code}: ${text.take(200)}")
                        parseDeepgram(JSONObject(text))
                    }
                }
            } catch (e: RateLimitException) { throw e }
            catch (e: IllegalStateException) {
                failure = e
                // 401/403 means the key is wrong: the next model would fail the same way.
                if (e.message?.contains("HTTP 40") == true && e.message?.contains("HTTP 400") != true) throw e
            }
        }
        throw failure ?: IllegalStateException("Deepgram فشل")
    }

    fun transcribeAssembly(audio: File, langCode: String?, checkCancelled: () -> Unit = {}): List<SubCue> {
        val key = settings.getKey("assemblyai") ?: throw IllegalStateException("مفتاح AssemblyAI غير محفوظ")
        fun call(req: Request): String = http.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (res.code == 429 || res.code == 503) throw RateLimitException("AssemblyAI HTTP ${res.code}: ${text.take(200)}",
                CloudSpeed.retryAfterMs(res.header("Retry-After")))
            if (!res.isSuccessful) throw IllegalStateException("AssemblyAI HTTP ${res.code}: ${text.take(200)}")
            text
        }
        val uploadUrl = CloudSpeed.retryRateLimit {
            JSONObject(call(Request.Builder().url("https://api.assemblyai.com/v2/upload").header("authorization", key)
                .post(audio.asRequestBody("application/octet-stream".toMediaType())).build())).getString("upload_url")
        }
        fun submit(models: List<String>): String {
            val l = lang(langCode)
            val body = JSONObject().put("audio_url", uploadUrl).put("speech_models", JSONArray(models))
                .apply { if (l != null) put("language_code", l) else put("language_detection", true) }
            return JSONObject(call(Request.Builder().url("https://api.assemblyai.com/v2/transcript").header("authorization", key)
                .post(body.toString().toRequestBody("application/json".toMediaType())).build())).getString("id")
        }
        val id = try { CloudSpeed.retryRateLimit { submit(ASSEMBLY_MODELS) } }
            catch (e: IllegalStateException) {
                // A model that does not know the language: retry with the 99-language model only.
                if (e is RateLimitException || e.message?.contains("HTTP 400") != true) throw e
                submit(listOf(ASSEMBLY_MODELS.last()))
            }
        val deadline = System.currentTimeMillis() + 20 * 60_000L
        while (System.currentTimeMillis() < deadline) {
            val t = JSONObject(call(Request.Builder().url("https://api.assemblyai.com/v2/transcript/$id").header("authorization", key).build()))
            when (t.optString("status")) {
                "completed" -> return parseAssemblySentences(JSONObject(call(
                    Request.Builder().url("https://api.assemblyai.com/v2/transcript/$id/sentences").header("authorization", key).build())))
                "error" -> throw IllegalStateException("AssemblyAI: " + t.optString("error").take(200))
            }
            // Stop polling at once when the user cancels the job.
            repeat(6) { checkCancelled(); Thread.sleep(500) }
        }
        throw IllegalStateException("AssemblyAI أخد وقت طويل")
    }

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
