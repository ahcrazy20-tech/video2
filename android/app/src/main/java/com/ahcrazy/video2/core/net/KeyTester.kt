package com.ahcrazy.video2.core.net

import com.ahcrazy.video2.data.AppSettings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class KeyStatus { VALID, INVALID, RATE_LIMITED, ERROR, UNSUPPORTED }

/** [models] are the models this key can really use (empty when the provider has no list or the key failed). */
data class KeyTestResult(val status: KeyStatus, val models: List<String> = emptyList(), val detail: String = "",
                         /** Google Cloud project NUMBER behind a Gemini key, when Google's reply reveals it (never a name or email). */
                         val project: String? = null) {
    /** Only a rejected key (401/403) may be offered for removal; busy, offline or untestable keys stay. */
    val removable get() = status == KeyStatus.INVALID
}

/**
 * Sends one tiny real request per provider. The key only ever goes to that provider's own API.
 * Never logs or returns the key.
 */
class KeyTester(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()) {

    companion object {
        private const val MAX_MODELS = 40
        fun statusOf(code: Int): KeyStatus = when {
            code in 200..299 -> KeyStatus.VALID
            code == 401 || code == 403 -> KeyStatus.INVALID
            code == 429 -> KeyStatus.RATE_LIMITED
            else -> KeyStatus.ERROR
        }

        /** Ids from an OpenAI-style `{"data":[{"id":..}]}` reply; Gemini prefixes ids with `models/`. */
        fun parseModelIds(json: String): List<String> {
            val root = JSONObject(json)
            val arr: JSONArray = root.optJSONArray("data") ?: root.optJSONArray("models") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                (o.optString("id").ifBlank { o.optString("name") }).removePrefix("models/").takeIf { it.isNotBlank() }
            }
        }

        private val projectPatterns = listOf(
            Regex("\"consumer\"\\s*:\\s*\"projects/(\\d{4,20})\""),
            Regex("\"containerInfo\"\\s*:\\s*\"(\\d{4,20})\""),
            Regex("(?i)project[s]?[ /#]+(\\d{6,20})"),
        )

        /** Project number from a Google error body, or null. Nothing else (no names, emails, keys) is read. */
        fun parseGoogleProjectNumber(body: String): String? = projectPatterns.firstNotNullOfOrNull { it.find(body)?.groupValues?.get(1) }

        /** Keeps only the models the chain uses when any are present, otherwise the first few. */
        fun relevant(all: List<String>, chain: List<String>): List<String> =
            chain.filter { it in all }.ifEmpty { all.take(MAX_MODELS) }
    }

    private fun get(url: String, headers: Map<String, String>): Pair<Int, String> {
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        return http.newCall(b.build()).execute().use { it.code to it.body?.string().orEmpty() }
    }

    fun test(providerId: String, apiKey: String): KeyTestResult = try {
        when (providerId) {
            "deepgram" -> deepgram(apiKey)
            "assemblyai" -> assembly(apiKey)
            in ChatClient.endpoints -> chat(providerId, apiKey)
            in AppSettings.geminiSlots -> chat("gemini", apiKey).let { r -> // backup Gemini keys are tested like the main one
                if (r.status == KeyStatus.INVALID) r else r.copy(project = geminiProjectNumber(apiKey))
            }
            else -> KeyTestResult(KeyStatus.UNSUPPORTED)
        }
    } catch (e: java.io.IOException) {
        KeyTestResult(KeyStatus.ERROR, detail = "ما قدرناش نوصل للمزود (نت؟)")
    } catch (e: Exception) {
        KeyTestResult(KeyStatus.ERROR, detail = e.javaClass.simpleName)
    }

    /**
     * Asks a Google API this key isn't enabled for; Google's refusal normally names the owning project NUMBER
     * ("projects/123…"). Returns null when the reply doesn't say. Only Google's own endpoint ever sees the key.
     */
    private fun geminiProjectNumber(key: String): String? = runCatching {
        val req = Request.Builder().url("https://youtube.googleapis.com/youtube/v3/i18nLanguages?part=snippet")
            .header("x-goog-api-key", key).build()
        http.newCall(req).execute().use { parseGoogleProjectNumber(it.body?.string().orEmpty().take(32 * 1024)) }
    }.getOrNull()

    private fun simple(url: String, headers: Map<String, String>): KeyTestResult {
        val (code, _) = get(url, headers)
        return KeyTestResult(statusOf(code), detail = "HTTP $code")
    }

    private fun deepgram(key: String): KeyTestResult {
        val h = mapOf("Authorization" to "Token $key")
        val (code, _) = get("https://api.deepgram.com/v1/projects", h)
        val status = statusOf(code)
        if (status != KeyStatus.VALID) return KeyTestResult(status, detail = "HTTP $code")
        val (mc, body) = get("https://api.deepgram.com/v1/models", h)
        val names = if (mc == 200) runCatching {
            val stt = JSONObject(body).getJSONArray("stt")
            (0 until stt.length()).map { stt.getJSONObject(it).optString("canonical_name") }.filter { it.isNotBlank() }.distinct()
        }.getOrDefault(emptyList()) else emptyList()
        // Show the Nova models the app uses; fall back to the app's chain when the list has no match.
        val shown = SttClient.DEEPGRAM_MODELS.filter { m -> names.any { it == m || it.startsWith("$m-") } }
            .ifEmpty { if (names.isEmpty()) SttClient.DEEPGRAM_MODELS else emptyList() }
        return KeyTestResult(KeyStatus.VALID, shown)
    }

    private fun assembly(key: String): KeyTestResult {
        val (code, _) = get("https://api.assemblyai.com/v2/transcript", mapOf("authorization" to key))
        val status = statusOf(code)
        // AssemblyAI has no per-key model list; the models are chosen per request, so list what the app asks for.
        return KeyTestResult(status, if (status == KeyStatus.VALID) SttClient.ASSEMBLY_MODELS else emptyList(), "HTTP $code")
    }

    /**
     * The daily key check: the same answer as [test] (valid / rejected / resting, the models on the list, the Google project of a
     * Gemini key) without the 1-token request per chain model, so it spends none of a key's free text quota. Workers AI has no list
     * to read, so it is the one provider that is still proven by a request.
     */
    fun quick(providerId: String, apiKey: String): KeyTestResult = try {
        when (providerId) {
            in AppSettings.geminiSlots -> chat("gemini", apiKey, pings = false).let { r ->
                if (r.status == KeyStatus.VALID || r.status == KeyStatus.RATE_LIMITED) r.copy(project = geminiProjectNumber(apiKey)) else r
            }
            in ChatClient.endpoints -> chat(providerId, apiKey, pings = false)
            else -> test(providerId, apiKey)
        }
    } catch (e: java.io.IOException) {
        KeyTestResult(KeyStatus.ERROR, detail = "offline")
    } catch (e: Exception) {
        KeyTestResult(KeyStatus.ERROR, detail = e.javaClass.simpleName)
    }

    private fun chat(id: String, key: String, pings: Boolean = true): KeyTestResult {
        // Workers AI has no model list on its OpenAI-compatible API: the key (ACCOUNT_ID:TOKEN) is proven by a 1-token request per chain model.
        if (id == "cloudflare") return cloudflare(key)
        val ep = ChatClient.endpoints.getValue(id)
        val auth = mapOf("Authorization" to "Bearer $key")
        // OpenRouter's /models is public, so it proves nothing about the key; /auth/key does.
        val (code, body) = if (id == "openrouter") get("https://openrouter.ai/api/v1/auth/key", auth)
            else get("${ep.baseUrl}/models", auth)
        val status = statusOf(code)
        if (status != KeyStatus.VALID) return KeyTestResult(status, detail = "HTTP $code")
        val chain = ModelChain.modelsFor(id, ep.defaultModel)
        val listed = if (id == "openrouter") ChatClient().openRouterFreeModels() else runCatching { parseModelIds(body) }.getOrDefault(emptyList())
        // A model that is listed can still be refused; ping each chain model with a 1-token request.
        val working = if (!pings) emptyList() else chain.filter { m -> ping(ep.baseUrl, key, m).let { it == KeyStatus.VALID || it == KeyStatus.RATE_LIMITED } }
        return KeyTestResult(KeyStatus.VALID,
            working.ifEmpty { relevant(listed, chain).takeIf { listed.isNotEmpty() } ?: emptyList() })
    }

    private fun cloudflare(key: String): KeyTestResult {
        val (base, token) = try { ChatClient.target("cloudflare", key) }
            catch (e: IllegalStateException) { return KeyTestResult(KeyStatus.INVALID, detail = "ACCOUNT_ID:TOKEN") }
        val statuses = ModelChain.modelsFor("cloudflare", "").associateWith { ping(base, token, it) }
        val working = statuses.filterValues { it == KeyStatus.VALID || it == KeyStatus.RATE_LIMITED }.keys.toList()
        if (working.isNotEmpty()) return KeyTestResult(KeyStatus.VALID, working)
        return KeyTestResult(if (KeyStatus.INVALID in statuses.values) KeyStatus.INVALID else KeyStatus.ERROR)
    }

    private fun ping(baseUrl: String, key: String, model: String): KeyStatus {
        val body = JSONObject().put("model", model).put("max_tokens", 1)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "hi"))).toString()
        val req = Request.Builder().url("$baseUrl/chat/completions").header("Authorization", "Bearer $key")
            .post(body.toRequestBody("application/json".toMediaType())).build()
        return runCatching { http.newCall(req).execute().use { statusOf(it.code) } }.getOrDefault(KeyStatus.ERROR)
    }
}

/** Remembers the last test result per provider (status + model names only, never keys). */
class KeyTestStore(ctx: android.content.Context) {
    private val prefs = ctx.getSharedPreferences("key-tests", android.content.Context.MODE_PRIVATE)
    fun save(id: String, r: KeyTestResult) {
        prefs.edit().putString(id, JSONObject().put("s", r.status.name).put("m", JSONArray(r.models)).put("d", r.detail).put("p", r.project ?: "").toString()).apply()
    }
    fun load(id: String): KeyTestResult? = prefs.getString(id, null)?.let { raw ->
        runCatching {
            val o = JSONObject(raw)
            KeyTestResult(KeyStatus.valueOf(o.getString("s")), o.getJSONArray("m").let { a -> (0 until a.length()).map(a::getString) }, o.optString("d"), o.optString("p").ifBlank { null })
        }.getOrNull()
    }
    fun clear(id: String) { prefs.edit().remove(id).apply() }
}
