package com.ahcrazy.video2.core.net

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.TranslatorProvider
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
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Non-2xx answer from an API. [retryAfterSec] comes from the Retry-After header when present. */
class HttpStatusException(val code: Int, val body: String, val retryAfterSec: Long? = null) :
    Exception("HTTP $code: ${body.take(200)}") {
    /** Daily / zero quota never recovers by waiting a few seconds, so don't burn retries on it. */
    val quotaExhausted: Boolean get() = code == 429 &&
        (body.contains("PerDay", true) || body.contains("limit: 0") || body.contains("billing", true))
}

/**
 * Retry with exponential backoff for transient failures (429 per-minute limits, 5xx, network blips).
 * This is what keeps a long Gemini job on Gemini instead of bailing to another provider on the first hiccup.
 */
object HttpRetry {
    private val retryable = setOf(408, 425, 429, 500, 502, 503, 504)

    fun <T> run(attempts: Int = 5, label: String = "", onNotice: ((String) -> Unit)? = null, block: () -> T): T {
        var n = 0
        while (true) {
            try { return block() } catch (e: Exception) {
                n++
                val transient = when (e) {
                    is HttpStatusException -> e.code in retryable && !e.quotaExhausted
                    is IOException -> true
                    else -> false
                }
                if (!transient || n >= attempts) throw e
                val wait = ((e as? HttpStatusException)?.retryAfterSec ?: (2L shl (n - 1)).coerceAtMost(30L))
                    .coerceIn(1L, 60L)
                onNotice?.invoke("$label: استنى ${wait}ث وبعيد المحاولة ($n/${attempts - 1})")
                Thread.sleep(wait * 1000 + (0..400).random())
            }
        }
    }

    /** Executes [req] and returns the body bytes, throwing [HttpStatusException] on non-2xx. */
    fun bytes(http: OkHttpClient, req: Request): ByteArray = http.newCall(req).execute().use { res ->
        val data = res.body?.bytes() ?: ByteArray(0)
        if (!res.isSuccessful) throw HttpStatusException(res.code, String(data, Charsets.UTF_8), res.header("Retry-After")?.trim()?.toLongOrNull())
        data
    }
}

/**
 * One OpenAI-compatible chat client drives Gemini/Groq/Cerebras/SambaNova/NVIDIA/Cohere/Z.ai/OpenRouter —
 * exactly like the iOS providers, which are all /chat/completions under the hood.
 */
class ChatClient(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()) {

    data class Endpoint(val baseUrl: String, val defaultModel: String)
    companion object {
        val endpoints = mapOf(
            "gemini" to Endpoint("https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
            "groq" to Endpoint("https://api.groq.com/openai/v1", "openai/gpt-oss-120b"),
            "cerebras" to Endpoint("https://api.cerebras.ai/v1", "llama-3.3-70b"),
            "sambanova" to Endpoint("https://api.sambanova.ai/v1", "DeepSeek-V3.2"),
            "nvidia" to Endpoint("https://integrate.api.nvidia.com/v1", "nvidia/nemotron-3-super-120b"),
            "cohere" to Endpoint("https://api.cohere.ai/compatibility/v1", "command-a-03-2025"),
            "zai" to Endpoint("https://api.z.ai/api/paas/v4", "glm-4.7-flash"),
            "openrouter" to Endpoint("https://openrouter.ai/api/v1", "openai/gpt-oss-120b:free"),
            "siliconflow" to Endpoint("https://api.siliconflow.cn/v1", "FunAudioLLM/SenseVoiceSmall")
        )
        /**
         * Gemini models share nothing in quota terms: when one is rate-limited / retired / at "limit: 0"
         * for a given key we try the next one on the SAME provider before the app ever fails over.
         */
        val geminiModels = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash")
        /** Providers known to accept response_format=json_object on their OpenAI-compatible endpoint. */
        private val jsonModeProviders = setOf("gemini", "groq", "openrouter")
    }

    /** Bare chat call (with retries). For Gemini, walks [geminiModels] when a model is limited or gone. */
    fun chat(providerId: String, apiKey: String, system: String, user: String, model: String? = null,
             json: Boolean = false, maxTokens: Int = 8192, onNotice: ((String) -> Unit)? = null): String {
        val ep = endpoints[providerId] ?: throw IllegalStateException("مزود غير معروف: $providerId")
        val models = when {
            model != null -> listOf(model)
            providerId == "gemini" -> geminiModels
            else -> listOf(ep.defaultModel)
        }
        var last: Exception? = null
        for (m in models) {
            try {
                return HttpRetry.run(label = "$providerId/$m", onNotice = onNotice) {
                    chatOnce(ep, providerId, apiKey, system, user, m, json, maxTokens)
                }
            } catch (e: HttpStatusException) {
                last = e
                if (e.code == 401 || (e.code == 403 && !e.body.contains("model", true))) throw e // bad key: another model won't help
                onNotice?.invoke("$providerId/$m مش متاح (${e.code}) — بجرب موديل تاني")
            }
        }
        throw last ?: IllegalStateException("فشل الاتصال بـ $providerId")
    }

    private fun chatOnce(ep: Endpoint, providerId: String, apiKey: String, system: String, user: String,
                         model: String, json: Boolean, maxTokens: Int): String {
        val body = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
            put("temperature", 0.2)
            put("max_tokens", maxTokens)
            if (json && providerId in jsonModeProviders) put("response_format", JSONObject().put("type", "json_object"))
        }
        val req = Request.Builder().url("${ep.baseUrl}/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val text = String(HttpRetry.bytes(http, req), Charsets.UTF_8)
        val choice = JSONObject(text).getJSONArray("choices").getJSONObject(0)
        // A "length" finish means the reply was cut off; we still return what arrived, and the caller
        // re-asks only for the lines that are missing instead of throwing the whole batch away.
        return choice.getJSONObject("message").optString("content", "")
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

/**
 * Contextual batch translation — port of TranslateService, hardened:
 *  - small JSON batches with ids, so a short/garbled reply can't shift lines;
 *  - lines the model skipped are re-requested (same provider) before anything else happens;
 *  - 429/5xx are retried with backoff and Gemini walks its own model list first;
 *  - failover to the next provider happens only for lines that STILL aren't translated.
 */
class TranslateClient(private val settings: AppSettings, private val chat: ChatClient = ChatClient()) {
    fun translateBatch(cues: List<SubCue>, targetEnglishName: String, preferred: TranslatorProvider,
                       onNotice: (String) -> Unit = {}): List<String> {
        val order = if (preferred == TranslatorProvider.AUTO) TranslatorProvider.failoverOrder
            else listOf(preferred) + TranslatorProvider.failoverOrder.filter { it != preferred }
        val result = arrayOfNulls<String>(cues.size)
        cues.forEachIndexed { i, c -> if (c.original.isBlank()) result[i] = "" }
        var last: Exception? = null
        for (p in order) {
            val missing = cues.indices.filter { result[it] == null }
            if (missing.isEmpty()) break
            if (p != TranslatorProvider.MYMEMORY && p.keyId?.let { settings.hasKey(it) } != true) continue // no key → skip silently
            try {
                val got = translateWith(p, missing.map { cues[it] }, targetEnglishName, onNotice)
                got.forEach { (local, text) -> result[missing[local]] = text }
            } catch (e: Exception) {
                last = e
                onNotice("${p.titleEn} فشل (${e.message?.take(90)}) — بنكمل بالمزود اللي بعده")
            }
        }
        if (result.any { it == null }) throw last ?: IllegalStateException("كل مزودي الترجمة فشلوا")
        return result.map { it!! }
    }

    /** Returns local-index → translation. Returns what it got if it makes partial progress; throws only on zero progress. */
    private fun translateWith(p: TranslatorProvider, cues: List<SubCue>, target: String, onNotice: (String) -> Unit): Map<Int, String> {
        if (p == TranslatorProvider.MYMEMORY) return myMemory(cues, target)
        val keyId = p.keyId ?: throw IllegalStateException("لا يحتاج مفتاح")
        val key = settings.getKey(keyId) ?: throw IllegalStateException("مفتاح ${p.titleAr} غير محفوظ")
        val out = HashMap<Int, String>()
        for (group in cues.indices.chunked(20)) {
            var pending = group
            var round = 0
            while (pending.isNotEmpty() && round < 3) {
                round++
                val reply = try {
                    chat.chat(p.id, key, systemPrompt(target), userPrompt(cues, pending, group.first()),
                        json = true, onNotice = onNotice)
                } catch (e: Exception) {
                    if (out.isNotEmpty()) return out else throw e
                }
                val parsed = parseReply(reply, pending.map { it + 1 }.toSet())
                parsed.forEach { (id, text) -> out[id - 1] = text }
                pending = pending.filter { it !in out }
                if (pending.isNotEmpty() && round < 3) onNotice("${p.titleEn}: ${pending.size} سطر ناقص — بطلبه تاني")
            }
            if (pending.isNotEmpty() && out.isEmpty()) throw IllegalStateException("${p.titleEn} رجّع رد غير مفهوم")
        }
        return out
    }

    private fun systemPrompt(target: String) =
        "You are a professional subtitle translator. Translate every subtitle line to $target. " +
        "Input is a JSON array of {\"id\":n,\"text\":\"...\"}; lines are consecutive, so use neighbouring lines as context " +
        "(sentences are often split across lines; keep the same speaker's tone and consistent terminology and names). " +
        "Output ONLY a JSON object: {\"translations\":[{\"id\":n,\"text\":\"...\"}]} with exactly one entry for EVERY input id, " +
        "same ids, never skip, merge or reorder lines, no explanations."

    private fun userPrompt(cues: List<SubCue>, ids: List<Int>, groupStart: Int): String {
        val arr = JSONArray()
        ids.forEach { arr.put(JSONObject().put("id", it + 1).put("text", cues[it].original)) }
        val ctx = (maxOf(0, groupStart - 3) until groupStart).joinToString(" / ") { cues[it].original }
        return (if (ctx.isNotBlank()) "Context (previous lines, do NOT translate): $ctx\n\n" else "") + arr.toString()
    }

    /** Accepts {"translations":[…]}, a bare array, an id→text object, or numbered lines. Only wanted ids with non-blank text. */
    private fun parseReply(raw: String, wanted: Set<Int>): Map<Int, String> {
        val text = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val out = HashMap<Int, String>()
        fun addArray(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optInt("id", -1)
                val t = o.optString("text", o.optString("translation", "")).trim()
                if (id in wanted && t.isNotBlank()) out[id] = t
            }
        }
        runCatching {
            val start = text.indexOfFirst { it == '{' || it == '[' }
            if (start >= 0) {
                if (text[start] == '[') addArray(JSONArray(text.substring(start, text.lastIndexOf(']') + 1)))
                else {
                    val obj = JSONObject(text.substring(start, text.lastIndexOf('}') + 1))
                    val arr = obj.optJSONArray("translations") ?: obj.optJSONArray("lines")
                    if (arr != null) addArray(arr)
                    else obj.keys().forEach { k -> k.toIntOrNull()?.let { id -> if (id in wanted && obj.optString(k).isNotBlank()) out[id] = obj.optString(k).trim() } }
                }
            }
        }
        if (out.isEmpty()) { // numbered-lines fallback
            val re = Regex("^\\s*(\\d+)\\s*[.):\\-]\\s*(.+)$")
            text.lines().forEach { l -> re.find(l)?.let { m -> val id = m.groupValues[1].toInt(); if (id in wanted) out[id] = m.groupValues[2].trim() } }
        }
        return out
    }

    /** MyMemory — no key at all, the always-available last resort (5K words/day). */
    private fun myMemory(cues: List<SubCue>, target: String): Map<Int, String> {
        val http = OkHttpClient()
        val out = HashMap<Int, String>()
        cues.forEachIndexed { i, cue ->
            runCatching {
                val q = java.net.URLEncoder.encode(cue.original, "UTF-8")
                val url = "https://api.mymemory.translated.net/get?q=$q&langpair=auto|${targetCode(target)}"
                http.newCall(Request.Builder().url(url).build()).execute().use { res ->
                    JSONObject(res.body!!.string()).getJSONObject("responseData").getString("translatedText")
                }
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { out[i] = it }
        }
        if (out.isEmpty()) throw IllegalStateException("MyMemory مردّش")
        return out
    }
    private fun targetCode(english: String) = when (english) {
        "Arabic" -> "ar"; "English" -> "en"; "Hindi" -> "hi"; "Urdu" -> "ur"; "French" -> "fr"
        "Turkish" -> "tr"; "German" -> "de"; "Spanish" -> "es"; "Russian" -> "ru"; "Persian" -> "fa"; else -> "id"
    }
}

/** Groq Whisper transcription (multipart) — the fast path of STTService. */
class SttClient(private val settings: AppSettings, private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS).build()) {

    fun transcribeGroq(audio: File, langCode: String?): List<SubCue> {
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
            if (!res.isSuccessful) throw IllegalStateException("Groq STT HTTP ${res.code}: ${text.take(200)}")
            val segs = JSONObject(text).optJSONArray("segments") ?: return emptyList()
            return (0 until segs.length()).map { i ->
                val s = segs.getJSONObject(i)
                SubCue(i, s.optDouble("start"), s.optDouble("end"), original = s.optString("text").trim())
            }
        }
    }
}
