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
import com.ahcrazy.video2.data.GeminiExhaustedException
import com.ahcrazy.video2.data.GeminiRefusedException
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
    // callTimeout: no single request may take longer than this in total (a slow reply used to hold a whole text step for minutes).
    .connectTimeout(30, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()) {

    data class Endpoint(val baseUrl: String, val defaultModel: String)
    /** Every model of the chain failed for a reason that may pass; [retryAfterMs] comes from Retry-After. */
    class TransientChatException(message: String, val retryAfterMs: Long?) : IllegalStateException(message)
    companion object {
        /** Pauses before extra passes over the model chain. */
        val ROUND_WAITS_MS = longArrayOf(5_000L, 15_000L, 30_000L)
        /** How long a provider model rests after its daily quota is spent. */
        const val QUOTA_REST_MS = 60 * 60_000L
        fun isQuotaExhausted(text: String) = text.contains("PerDay", true) || text.contains("limit: 0") || text.contains("billing", true) ||
            text.contains("daily free allocation", true) // Cloudflare: the 10,000 free neurons of the day are spent
        val endpoints = mapOf(
            "gemini" to Endpoint("https://generativelanguage.googleapis.com/v1beta/openai", "gemini-3.8-flash"),
            "groq" to Endpoint("https://api.groq.com/openai/v1", "openai/gpt-oss-120b"),
            "cerebras" to Endpoint("https://api.cerebras.ai/v1", "qwen-3.8-27b"),
            "sambanova" to Endpoint("https://api.sambanova.ai/v1", "DeepSeek-V3.2"),
            "nvidia" to Endpoint("https://integrate.api.nvidia.com/v1", "qwen/qwen4-35b-a3b"),
            "cohere" to Endpoint("https://api.cohere.ai/compatibility/v1", "command-a-03-2025"),
            "zai" to Endpoint("https://api.z.ai/api/paas/v4", "glm-4.7-flash"),
            "openrouter" to Endpoint("https://openrouter.ai/api/v1", "google/gemma-4-31b-it:free"),
            // Workers AI's OpenAI-compatible API: the account id is part of the URL, so the saved key is "ACCOUNT_ID:API_TOKEN" (see [target]).
            "cloudflare" to Endpoint("https://api.cloudflare.com/client/v4/accounts/ACCOUNT_ID/ai/v1", "@cf/google/gemma-4-26b-a4b-it")
        )
        /**
         * The base URL and the bearer token for one saved key. Cloudflare needs the account id in the URL, so its key is saved as
         * `ACCOUNT_ID:API_TOKEN`; every other provider's URL is fixed and the key is the token.
         */
        fun target(providerId: String, apiKey: String): Pair<String, String> {
            val base = endpoints.getValue(providerId).baseUrl
            if (providerId != "cloudflare") return base to apiKey
            val i = apiKey.indexOf(':')
            if (i <= 0 || i == apiKey.lastIndex) throw IllegalStateException("مفتاح Cloudflare لازم يكون بالشكل ACCOUNT_ID:TOKEN")
            return base.replace("ACCOUNT_ID", apiKey.substring(0, i).trim()) to apiKey.substring(i + 1).trim()
        }
        /** Short stable tag of a key (never the key) used to cool a model down for that key only. */
        fun keyTag(key: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray()).take(3).joinToString("") { "%02x".format(it) }
    }

    /**
     * A caller that gave up (BlockingDeadline, a stopped job) interrupts this thread. A network read is not interrupted by that, so
     * without this check the rest of the model chain would still be walked, one slow request after another.
     */
    private fun stopIfInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("the caller gave up")
    }

    /**
     * A temporary failure (429 per-minute limit, 503, 5xx, network blip) must not make the caller drop the
     * whole batch and fail over to another provider: after every model of the chain was tried, wait with
     * backoff and walk the chain again a few times. A daily quota (it never recovers by waiting) is not retried.
     */
    fun chat(providerId: String, apiKey: String, system: String, user: String, model: String? = null,
             usage: ModelUsage? = null, cooldowns: ModelCooldowns = ModelCooldowns.shared,
             sleep: (Long) -> Unit = Thread::sleep): String =
        chatKeys(providerId, listOf(apiKey), system, user, model, usage, cooldowns, sleep)

    /**
     * Like [chat] with several saved keys of one provider: when a key (or every model of it) stops with a limit, a
     * quota or a rejected key, the next key is tried at once; only after every key was tried does the waiting
     * backoff start. Each key keeps its own model cool-downs, so one key resting never blocks another.
     */
    fun chatKeys(providerId: String, apiKeys: List<String>, system: String, user: String, model: String? = null,
                 usage: ModelUsage? = null, cooldowns: ModelCooldowns = ModelCooldowns.shared,
                 sleep: (Long) -> Unit = Thread::sleep): String {
        val keys = apiKeys.filter { it.isNotBlank() }.distinct()
        if (keys.isEmpty()) throw IllegalStateException("مفيش مفتاح محفوظ لـ ${ModelChain.displayName(providerId)}")
        var round = 0
        while (true) {
            stopIfInterrupted()
            try {
                return roundOverKeys(providerId, keys, system, user, model, usage, cooldowns)
            } catch (e: TransientChatException) {
                if (round >= ROUND_WAITS_MS.size) throw e
                val wait = maxOf(ROUND_WAITS_MS[round], e.retryAfterMs ?: 0L).coerceAtMost(45_000L)
                round++
                sleep(wait)
            }
        }
    }

    private fun roundOverKeys(providerId: String, keys: List<String>, system: String, user: String, model: String?,
                              usage: ModelUsage?, cooldowns: ModelCooldowns): String {
        if (keys.size == 1) return chatRound(providerId, keys[0], system, user, model, usage, cooldowns, "", true)
        val ep = endpoints[providerId] ?: throw IllegalStateException("مزود غير معروف: $providerId")
        val models = if (model != null) listOf(model) else ModelChain.modelsFor(providerId, ep.defaultModel)
        // Keys that still have a model not resting go first; resting ones are the last resort.
        val ordered = keys.sortedBy { k -> if (models.any { !cooldowns.isCooling("$providerId#${keyTag(k)}/$it") }) 0 else 1 }
        var transient: TransientChatException? = null
        var failure: Exception? = null
        for ((n, key) in ordered.withIndex()) {
            stopIfInterrupted()
            try {
                return chatRound(providerId, key, system, user, model, usage, cooldowns, keyTag(key), n == ordered.lastIndex)
            } catch (e: TransientChatException) { transient = e; failure = e }
            catch (e: IllegalStateException) { failure = e } // includes a rejected key (401/403) and a daily quota: next key
            usage?.switched()
        }
        transient?.let { throw it }
        throw failure ?: IllegalStateException("كل مفاتيح ${ModelChain.displayName(providerId)} فشلت")
    }

    private fun chatRound(providerId: String, apiKey: String, system: String, user: String, model: String?,
                          usage: ModelUsage?, cooldowns: ModelCooldowns, keyTag: String = "", waitOnLast: Boolean = true): String {
        val ep = endpoints[providerId] ?: throw IllegalStateException("مزود غير معروف: $providerId")
        val (base, bearer) = target(providerId, apiKey)
        // A model the caller chose is the only one tried; otherwise walk the provider's chain.
        val models = if (model != null) listOf(model) else ModelChain.modelsFor(providerId, ep.defaultModel)
        val scope = if (keyTag.isEmpty()) providerId else "$providerId#$keyTag"
        // A model another stage (or an earlier run) found out of daily quota is skipped, unless nothing else is left.
        val ledger = UsageLedgers.shared
        val resting = cooldowns.available(models.map { "$scope/$it" }).map { it.removePrefix("$scope/") }
        val candidates = resting.filterNot { ledger?.isModelParked(scope, it) == true }.ifEmpty { resting }
        var failure = ""
        var transient = false
        var retryAfter: Long? = null
        for ((n, name) in candidates.withIndex()) {
            stopIfInterrupted()
            val last = n == candidates.lastIndex
            val body = JSONObject().apply {
                put("model", name)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", system))
                    put(JSONObject().put("role", "user").put("content", user))
                })
                put("temperature", 0.2)
            }
            val req = Request.Builder().url("$base/chat/completions")
                .header("Authorization", "Bearer $bearer")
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
                    when (ModelChain.classify(res.code, text)) {
                        FailoverAction.COOL_DOWN_AND_NEXT ->
                            throw RateLimitException(failure, CloudSpeed.retryAfterMs(res.header("Retry-After")))
                        FailoverAction.STOP -> throw IllegalStateException(failure)
                        FailoverAction.NEXT_MODEL -> null
                    }
                }
            }
            try {
                // Wait and retry only on the last model; otherwise switch to the next model at once.
                val reply = if (last && waitOnLast) CloudSpeed.retryRateLimit { attempt() } else attempt()
                if (reply != null) { usage?.used(providerId, name); return reply }
            } catch (e: RateLimitException) {
                cooldowns.coolDown("$scope/$name", e.retryAfterMs)
                // A spent daily quota is remembered across restarts and stages (it never recovers by waiting a minute).
                if (isQuotaExhausted(failure)) UsageLedgers.shared?.parkModel(scope, name, System.currentTimeMillis() + QUOTA_REST_MS)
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

    /**
     * One plain request to one model of a provider: no retry, no waiting, no cool-down. Returns the HTTP status (0 = no connection) and
     * the answer text on success or the start of the error text. Used by the daily check of a model (`ModelDiscovery`).
     */
    internal fun askOnce(providerId: String, apiKey: String, model: String, system: String, user: String): Pair<Int, String> {
        if (providerId !in endpoints) return 0 to "unknown provider"
        val (base, bearer) = try { target(providerId, apiKey) } catch (e: IllegalStateException) { return 0 to e.message.orEmpty() }
        val body = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
            put("temperature", 0.2)
        }
        val req = Request.Builder().url("$base/chat/completions").header("Authorization", "Bearer $bearer")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return try {
            http.newCall(req).execute().use { res ->
                val text = res.body?.string().orEmpty()
                if (res.isSuccessful) res.code to (runCatching { JSONObject(text).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content") }.getOrDefault(""))
                else res.code to text.take(500)
            }
        } catch (e: java.io.IOException) { 0 to e.message.orEmpty() }
    }

    /**
     * One request to Gemini's OpenAI-compatible endpoint with no retrying: the router decides what a failure means.
     * No `temperature` is sent: Google asks Gemini 3 to keep its default (a lower value can loop or degrade the answer).
     * [effort] (`low`/`medium`, see [GeminiThinking]) limits how long the model thinks; a model that refuses the field is
     * asked once more without it and remembered. [timeoutMs] cuts a request that hangs so the router moves to the next
     * model or key instead of waiting out the whole call limit.
     */
    internal fun geminiAttempt(apiKey: String, model: String, system: String, user: String,
                               effort: String? = null, timeoutMs: Long? = null): GeminiAttempt {
        val asked = effort?.takeUnless { GeminiThinking.refusedBy(model) }
        val first = geminiCall(apiKey, model, system, user, asked, timeoutMs)
        if (asked != null && first is GeminiAttempt.Error && GeminiThinking.isEffortRefusal(first.status, first.body)) {
            GeminiThinking.markRefused(model)
            return geminiCall(apiKey, model, system, user, null, timeoutMs)
        }
        return first
    }

    private fun geminiCall(apiKey: String, model: String, system: String, user: String,
                           effort: String?, timeoutMs: Long?): GeminiAttempt {
        val body = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
            if (effort != null) put("reasoning_effort", effort)
        }
        val req = Request.Builder().url("${endpoints.getValue("gemini").baseUrl}/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val client = if (timeoutMs != null) http.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build() else http
        return try {
            client.newCall(req).execute().use { res ->
                val text = res.body?.string().orEmpty()
                if (res.isSuccessful) {
                    val choice = runCatching { JSONObject(text).getJSONArray("choices").getJSONObject(0) }.getOrNull()
                    val reply = runCatching { choice?.getJSONObject("message")?.getString("content") }.getOrNull()
                    // An empty or malformed 200 is treated like a hiccup, not a translation, but its reason is kept. An answer the
                    // content filter cut in the middle is a refusal too, not a short translation.
                    if (reply.isNullOrBlank() || GeminiRefusal.code(choice?.optString("finish_reason")) != null) emptyReply(text)
                    else GeminiAttempt.Text(reply)
                } else GeminiAttempt.Error(res.code, text.take(4000), com.ahcrazy.video2.core.media.retryAfterMillis(res.header("Retry-After")))
            }
        } catch (e: java.io.IOException) {
            val timedOut = e is java.net.SocketTimeoutException || e.message.equals("timeout", ignoreCase = true)
            GeminiAttempt.Error(0, if (timedOut && timeoutMs != null) "no answer within ${timeoutMs / 1000} s" else e.message.orEmpty())
        }
    }

    /**
     * A 200 that holds no text. Google says why in `finish_reason` (`content_filter: PROHIBITED_CONTENT` = its filter refused this
     * text, `length`, `stop` with nothing written ...): that goes into the note, and a refusal is marked [GeminiAttempt.Error.blocked].
     */
    internal fun emptyReply(responseBody: String): GeminiAttempt.Error {
        val choice = runCatching { JSONObject(responseBody).getJSONArray("choices").getJSONObject(0) }.getOrNull()
        val finish = choice?.optString("finish_reason").orEmpty()
        val promptBlock = runCatching { JSONObject(responseBody).optJSONObject("prompt_feedback")?.optString("block_reason").orEmpty() }.getOrDefault("")
        val refusal = promptBlock.ifBlank { GeminiRefusal.code(finish).orEmpty() }
        return when {
            refusal.isNotBlank() -> GeminiAttempt.refused(refusal)
            choice == null -> GeminiAttempt.Error(0, "empty reply (no choices in the answer)")
            else -> GeminiAttempt.Error(0, "empty reply" + if (finish.isNotBlank()) " (finish_reason=$finish)" else "")
        }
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
class AlignmentException(
    /** Set when Gemini had refused these lines before the other provider's reply did not match: the smaller halves skip Gemini. */
    val refused: GeminiRefusedException? = null,
) : IllegalStateException("رد المترجم ناقص أو سطوره مش مظبوطة")

/** Contextual batch translation with automatic failover — port of TranslateService. */
class TranslateClient(private val settings: AppSettings, private val chat: ChatClient = ChatClient(),
                      private val cache: TranslationCache? = null) {
    private val http = OkHttpClient()

    /**
     * A router over every saved Gemini key (main + backups) for one translation job. Keys that hit a daily limit are
     * remembered in [health] (by slot and a short digest of the key, never the key) so a restart doesn't hit them again.
     */
    internal fun geminiRouter(health: android.content.SharedPreferences?, check: () -> Unit = {},
                              models: List<String>? = null,
                              paceMs: Long = com.ahcrazy.video2.data.GEMINI_TRANSLATE_PACE_MS,
                              stage: UsageStage = UsageStage.TRANSLATE,
                              maxWaitMs: Long = Long.MAX_VALUE,
                              effort: String? = GeminiThinking.forStage(stage),
                              attemptTimeoutMs: Long? = null,
                              trace: ((String) -> Unit)? = null,
                              /** true: the main translation waits (with a countdown) between tries once Gemini failed three times in a row. */
                              patient: Boolean = false,
                              // Last on purpose: callers pass their status handler as the trailing lambda.
                              onEvent: (GeminiTranslateEvent) -> Unit = {}): GeminiTranslateRouter {
        val keys = AppSettings.geminiSlots.mapNotNull { slot -> settings.getKey(slot)?.let { slot to it } }.distinctBy { it.second }
        val slots = keys.map { (slot, key) -> GeminiKeyPool.label(slot, key) }
        val pool = if (health != null) GeminiKeyPool.forApp(health, slots) else GeminiKeyPool(slots)
        // Light text analysis tries the lite models first: each model has its own daily quota per project, so this keeps the
        // best model's quota for translation. Keys are used round-robin so the nine projects' quotas wear evenly.
        val chain = models ?: if (stage == UsageStage.DUB_ANALYSIS) ModelChain.liteFirst("gemini") else ModelChain.modelsFor("gemini", "gemini-3.8-flash")
        return GeminiTranslateRouter(keys.map { it.second }, chain, pool, paceMs = paceMs,
            check = check, onEvent = onEvent, stage = stage, spread = true, maxWaitMs = maxWaitMs, patient = patient,
            bench = if (stage == UsageStage.TRANSCRIBE) ModelBench.transcribe else ModelBench.shared,
            requestGate = if (health != null) com.ahcrazy.video2.core.tasks.GeminiRequests.shared else null,
            send = { secret, model, system, user ->
                val started = System.nanoTime()
                chat.geminiAttempt(secret, model, system, user, effort, attemptTimeoutMs).also { result ->
                    trace?.let { t -> TextTrace.attempt(model, result, (System.nanoTime() - started) / 1_000_000L)?.let(t) }
                }
            })
    }

    fun translateBatch(cues: List<SubCue>, source: SubLang, target: SubLang, preferred: TranslatorProvider,
                       baseContext: TranslationContext = TranslationContext(), allowKeyless: Boolean = true,
                       usage: ModelUsage? = null, gemini: GeminiTranslateRouter? = null,
                       fallbackAfterGemini: Boolean = true,
                       /** Google's filter already refused these lines: Gemini is not asked for them again. */
                       refused: GeminiRefusedException? = null): List<String> {
        val context = baseContext.copy(tones = TranslationPrompts.toneNote(cues), speakers = TranslationPrompts.speakerNote(cues))
        // Same lines + same language pair + same instructions and context as an earlier run: reuse its result, no request.
        val cacheKey = cache?.let {
            TranslationCache.key(source.code, target.code, TranslationPrompts.translatorSystem(target.englishName,
                source.takeUnless { s -> s == SubLang.AUTO }?.englishName, context), cues.map { it.original })
        }
        if (cacheKey != null) cache?.get(cacheKey, cues.size)?.let { return it }
        return translateBatchUncached(cues, source, target, preferred, context, allowKeyless, usage, gemini, fallbackAfterGemini, refused)
            .also { out -> if (cacheKey != null) cache?.put(cacheKey, out) }
    }

    private fun translateBatchUncached(cues: List<SubCue>, source: SubLang, target: SubLang, preferred: TranslatorProvider,
                                       context: TranslationContext, allowKeyless: Boolean, usage: ModelUsage?,
                                       gemini: GeminiTranslateRouter?, fallbackAfterGemini: Boolean,
                                       refusedBefore: GeminiRefusedException?): List<String> {
        val order = if (preferred == TranslatorProvider.AUTO) TranslatorProvider.failoverOrder
            else listOf(preferred) + TranslatorProvider.failoverOrder.filter { it != preferred }
        var last: Exception? = null
        var misaligned = false
        // Gemini ran out of quota: keyed providers may still help, but MyMemory (5K words/day, per line) must never be the
        // reason a job fails; the job stops with Gemini's own message and resumes from its checkpoint later.
        var geminiOut: GeminiExhaustedException? = null
        // Gemini kept failing (overloaded, unreachable): the same rule, the user's choice decides.
        var geminiDown: GeminiUnavailableException? = null
        // Google's filter refused these lines: the same rule again, and Gemini is not asked for them a second time.
        var refused = refusedBefore
        val usable = order.filter { it.supportedOnAndroid && (it != TranslatorProvider.GEMINI || refusedBefore == null) &&
            if (it.keyId == null) allowKeyless || it != TranslatorProvider.MYMEMORY else settings.hasKey(it.id) }
        for (p in usable) {
            if (p == TranslatorProvider.MYMEMORY && (geminiOut != null || geminiDown != null || refused != null)) continue
            try {
                if (p == TranslatorProvider.GEMINI && gemini != null && gemini.hasKeys)
                    return translateWithGemini(gemini, cues, source, target, context, usage)
                return translateWith(p, cues, source, target, context, usage)
            }
            // Gemini keeps the batch: a misaligned reply is retried by the caller in smaller halves, not handed to Groq.
            catch (e: AlignmentException) { if (p == TranslatorProvider.GEMINI && gemini != null && cues.size > 1) throw e; misaligned = true; last = e }
            // Gemini is only overloaded/unreachable after many waits: stop here (progress is saved) unless the user chose to go on
            // with the other keyed providers (never MyMemory), like after a spent quota.
            catch (e: GeminiUnavailableException) { if (!fallbackAfterGemini) throw e; geminiDown = e; last = e }
            catch (e: GeminiRefusedException) { if (!fallbackAfterGemini) throw e; refused = e; last = e }
            // The user chooses: wait for Gemini (stop here, progress saved) or continue with Groq/others (button on the job card).
            catch (e: GeminiExhaustedException) { if (!fallbackAfterGemini) throw e; geminiOut = e; last = e }
            catch (e: Exception) { last = e }
        }
        // Lets the caller retry with a smaller batch.
        refused?.let { r ->
            if (misaligned && cues.size > 1) throw AlignmentException(r)
            throw GeminiRefusedException(r.code, last?.takeIf { it !is GeminiRefusedException }?.message)
        }
        geminiOut?.let { throw it }
        geminiDown?.let { throw it }
        if (misaligned) throw AlignmentException()
        throw last ?: IllegalStateException("كل مزودي الترجمة فشلوا")
    }

    private fun translateWithGemini(router: GeminiTranslateRouter, cues: List<SubCue>, source: SubLang, target: SubLang,
                                    context: TranslationContext, usage: ModelUsage?): List<String> {
        val out = router.run(
            TranslationPrompts.translatorSystem(target.englishName, source.takeUnless { it == SubLang.AUTO }?.englishName, context),
            SubtitleText.numbered(cues.map { it.original }))
        usage?.used("gemini", out.model)
        return SubtitleText.parseNumbered(out.text, cues.size, keep = cues.map { it.original }) ?: throw AlignmentException()
    }

    private fun translateWith(p: TranslatorProvider, cues: List<SubCue>, source: SubLang, target: SubLang,
                              context: TranslationContext, usage: ModelUsage?): List<String> {
        if (p == TranslatorProvider.MYMEMORY) return myMemory(cues, source, target).also { usage?.used("mymemory", "free") }
        val keys = settings.getKeys(p.id).ifEmpty { throw IllegalStateException("مفتاح ${p.titleAr} غير محفوظ") }
        val out = chat.chatKeys(p.id, keys,
            system = TranslationPrompts.translatorSystem(target.englishName,
                source.takeUnless { it == SubLang.AUTO }?.englishName, context),
            user = SubtitleText.numbered(cues.map { it.original }), usage = usage)
        return SubtitleText.parseNumbered(out, cues.size, keep = cues.map { it.original }) ?: throw AlignmentException()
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

/** Speech-to-text: Groq Whisper, Deepgram Nova-3, AssemblyAI and Cohere Transcribe 2, tried in order with automatic failover. */
class SttClient(private val settings: AppSettings, private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS).build()) {

    companion object {
        val DEEPGRAM_MODELS = listOf("nova-3", "nova-2")
        val ASSEMBLY_MODELS = listOf("universal-3-5-pro", "universal-2")
        /** Providers that can transcribe, best first. */
        val autoOrder = listOf("groq", "deepgram", "assemblyai", "cohere")

        /**
         * [preferred] first (when it has a key), then the other providers that have a key. For an Arabic source Cohere comes first among
         * the others: on Cohere's own table of dialect speech Whisper large-v3 makes 56% word errors against 37% (Saudi dialects), so
         * Groq's Whisper is the weaker choice there. Everything else keeps its old order, with Cohere last.
         */
        fun order(preferred: String, language: String? = null, hasKey: (String) -> Boolean): List<String> {
            val base = if (CohereStt.isArabic(language)) listOf("cohere") + autoOrder.filter { it != "cohere" } else autoOrder
            val rest = base.filter { it != preferred }
            val all = if (preferred in autoOrder) listOf(preferred) + rest else base
            return all.filter(hasKey).ifEmpty { listOf(if (preferred in autoOrder) preferred else "groq") }
        }

        /** The pre-recorded request: utterances with times, punctuation, and (when [diarize]) a speaker number on each utterance. */
        fun deepgramUrl(model: String, language: String?, diarize: Boolean): String =
            "https://api.deepgram.com/v1/listen?model=$model&smart_format=true&utterances=true" +
                (if (diarize) "&diarize=true" else "") + (if (language != null) "&language=$language" else "&detect_language=true")

        /** A 400 on a request that asked for diarization is asked once more without it (the language or model may not offer it). */
        fun retryWithoutDiarize(diarize: Boolean, message: String?): Boolean = diarize && message?.contains("HTTP 400") == true

        /** Deepgram utterances → cues (seconds). */
        fun parseDeepgram(json: JSONObject): List<SubCue> {
            val results = json.optJSONObject("results") ?: return emptyList()
            val utt = results.optJSONArray("utterances")
            if (utt != null && utt.length() > 0) return (0 until utt.length()).map { i ->
                val u = utt.getJSONObject(i)
                // With diarization every utterance names its voice (0, 1, ...): the same Speaker_N label Gemini's transcript uses.
                val who = u.optInt("speaker", -1)
                SubCue(i, u.optDouble("start"), u.optDouble("end"), original = u.optString("transcript").trim(),
                    speaker = if (who >= 0) "Speaker_${who + 1}" else "")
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
                    "deepgram" -> overKeys("deepgram", "Deepgram") { k, wait -> transcribeDeepgram(audio, langCode, k, wait) }
                    "assemblyai" -> overKeys("assemblyai", "AssemblyAI") { k, wait -> transcribeAssembly(audio, langCode, checkCancelled, k, wait) }
                    "cohere" -> overKeys("cohere", "Cohere") { k, wait -> transcribeCohere(audio, langCode, k, wait, checkCancelled) }
                    else -> transcribeGroq(audio, langCode)
                }
                used(id)
                return cues
            } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
            catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException("مفيش مزود تفريغ")
    }

    /**
     * Tries each saved key of a provider in turn: a key that is limited, out of quota or rejected hands over to the
     * next key at once (no waiting); only the last key waits out a short rate limit. A key that just failed rests for
     * a while so the next job does not start with it.
     */
    private fun <T> overKeys(id: String, title: String, call: (key: String, wait: Boolean) -> T): T {
        val all = settings.getKeys(id).ifEmpty { throw IllegalStateException("مفتاح $title غير محفوظ") }
        val keys = all.sortedBy { if (resting.isCooling("$id#${ChatClient.keyTag(it)}")) 1 else 0 }
        var last: Exception? = null
        for ((n, key) in keys.withIndex()) {
            try { return call(key, n == keys.lastIndex) }
            catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
            catch (e: RateLimitException) { resting.coolDown("$id#${ChatClient.keyTag(key)}", e.retryAfterMs); last = e }
            catch (e: IllegalStateException) {
                // A rejected key rests long; any other failure only a little.
                val bad = e.message?.contains(Regex("HTTP 40[123]")) == true
                resting.coolDown("$id#${ChatClient.keyTag(key)}", if (bad) 15 * 60_000L else 30_000L); last = e
            }
        }
        throw last!!
    }
    private val resting = ModelCooldowns.shared
    private fun <T> maybeWait(wait: Boolean, b: () -> T): T = if (wait) CloudSpeed.retryRateLimit { b() } else b()

    private fun lang(langCode: String?) = langCode?.takeIf { it.isNotBlank() && it != "auto" }

    fun transcribeDeepgram(audio: File, langCode: String?, key: String? = null, wait: Boolean = true): List<SubCue> {
        val key = key ?: settings.getKey("deepgram") ?: throw IllegalStateException("مفتاح Deepgram غير محفوظ")
        var failure: Exception? = null
        for (model in DEEPGRAM_MODELS) {
            // Diarization (who speaks which line) comes with the transcript at a small extra price; a language or model that
            // refuses it (HTTP 400) is asked again without it, so the transcript is never lost for the sake of the labels.
            var diarize = true
            while (true) {
                val req = Request.Builder().url(deepgramUrl(model, lang(langCode), diarize)).header("Authorization", "Token $key")
                    .post(audio.asRequestBody("audio/mp4".toMediaType())).build()
                try {
                    return maybeWait(wait) {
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
                    if (retryWithoutDiarize(diarize, e.message)) { diarize = false; continue }
                    failure = e
                    // 401/403 means the key is wrong: the next model would fail the same way.
                    if (e.message?.contains("HTTP 40") == true && e.message?.contains("HTTP 400") != true) throw e
                    break
                }
            }
        }
        throw failure ?: IllegalStateException("Deepgram فشل")
    }

    fun transcribeAssembly(audio: File, langCode: String?, checkCancelled: () -> Unit = {}, key: String? = null, wait: Boolean = true): List<SubCue> {
        val key = key ?: settings.getKey("assemblyai") ?: throw IllegalStateException("مفتاح AssemblyAI غير محفوظ")
        fun <T> retry(b: () -> T): T = if (wait) CloudSpeed.retryRateLimit { b() } else b()
        fun call(req: Request): String = http.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (res.code == 429 || res.code == 503) throw RateLimitException("AssemblyAI HTTP ${res.code}: ${text.take(200)}",
                CloudSpeed.retryAfterMs(res.header("Retry-After")))
            if (!res.isSuccessful) throw IllegalStateException("AssemblyAI HTTP ${res.code}: ${text.take(200)}")
            text
        }
        val uploadUrl = retry {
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
        val id = try { retry { submit(ASSEMBLY_MODELS) } }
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

    /**
     * Cohere Transcribe 2: the part is decoded and sent as wav windows of at most 12 minutes (the file cap is 25 MB and it takes no
     * m4a), words with times come back and become caption lines. A model it does not know hands over to the nano model; a language it
     * does not cover, a limit or a bad key fails the part so the next speech engine takes it.
     */
    fun transcribeCohere(audio: File, langCode: String?, key: String? = null, wait: Boolean = true, checkCancelled: () -> Unit = {}): List<SubCue> {
        val key = key ?: settings.getKey("cohere") ?: throw IllegalStateException("مفتاح Cohere غير محفوظ")
        val language = CohereStt.language(langCode) ?: throw IllegalStateException("Cohere Transcribe مش بيدعم اللغة دي")
        val started = System.currentTimeMillis()
        val windows = com.ahcrazy.video2.data.CohereAudio.windows(audio, checkCancelled)
        try {
            val out = ArrayList<SubCue>()
            var model = 0
            fun ask(file: File): JSONObject {
                while (true) {
                    try { return requestCohere(file, CohereStt.MODELS[model], language, key, wait) }
                    catch (e: CohereHttpException) {
                        if (!CohereStt.modelRefused(e.code, e.body) || model >= CohereStt.MODELS.lastIndex) throw e
                        model++
                    }
                }
            }
            for (w in windows) {
                checkCancelled()
                CohereStt.toCues(ask(w.file), language).forEach { c ->
                    out += c.copy(index = out.size, startSec = c.startSec + w.offsetSec, endSec = c.endSec + w.offsetSec)
                }
            }
            com.ahcrazy.video2.data.DiagLog.log("transcribe", "cohere ${CohereStt.MODELS[model]}: ${windows.size} windows, ${out.size} lines in " +
                "${(System.currentTimeMillis() - started) / 1000} s (language $language)")
            return out
        } finally { windows.forEach { it.file.delete() } }
    }

    private class CohereHttpException(val code: Int, val body: String) : IllegalStateException("Cohere STT HTTP $code: ${body.take(200)}")

    private fun requestCohere(file: File, model: String, language: String, key: String, wait: Boolean): JSONObject {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("language", language)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("timestamp_granularities[]", "word")
            .addFormDataPart("file", "audio.wav", file.asRequestBody("audio/wav".toMediaType()))
            .build()
        val req = Request.Builder().url(CohereStt.URL).header("Authorization", "Bearer $key").post(body).build()
        return maybeWait(wait) {
            http.newCall(req).execute().use { res ->
                val text = res.body?.string().orEmpty()
                if (res.code == 429 || res.code == 503) throw RateLimitException("Cohere STT HTTP ${res.code}: ${text.take(200)}",
                    CloudSpeed.retryAfterMs(res.header("Retry-After")))
                if (!res.isSuccessful) throw CohereHttpException(res.code, text)
                JSONObject(text)
            }
        }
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
