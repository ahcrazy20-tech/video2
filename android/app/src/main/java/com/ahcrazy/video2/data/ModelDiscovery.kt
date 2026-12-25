package com.ahcrazy.video2.data

import android.content.Context
import android.content.SharedPreferences
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.KeyTester
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelProbe
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Once a day (and on the first start after an update) asks each keyed provider for its live model list and leaves out of the chain
 * every model it no longer lists, so a retired model costs no request and no wait. A model that is new to the chain also passes a
 * three-line Arabic check once ([ModelProbe]). What a provider said is kept on the phone and applied at start-up; a phone that is
 * offline keeps the fixed chains. Keys only ever go to their own provider.
 */
internal object ModelDiscovery {
    private const val PREFS = "model-discovery"
    private const val DAY_MS = 24 * 3_600_000L
    private const val REJECT_MS = 7 * DAY_MS
    /** Providers whose chain has several models; the others keep one default and have nothing to discover. */
    val PROVIDERS = listOf("groq", "cerebras", "nvidia", "openrouter", "gemini")
    val PROBE_ONLY = listOf("cloudflare")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context, now: Long = System.currentTimeMillis()) = applyStored(prefs(context), now)

    internal fun applyStored(prefs: SharedPreferences, now: Long) {
        ModelChain.live = PROVIDERS.mapNotNull { p -> prefs.getStringSet("live:$p", null)?.let { p to it.toSet() } }.toMap()
        ModelChain.rejected = prefs.all.entries.filter { (k, v) -> k.startsWith("bad:") && v is Long && now - v < REJECT_MS }
            .map { it.key.removePrefix("bad:") }.toSet()
    }

    /** Runs [refresh] by itself at most once a day; nothing to do (and nothing recorded) while no provider has a key or the phone is offline. */
    fun refreshIfDue(context: Context, settings: AppSettings, now: Long = System.currentTimeMillis()) {
        val p = prefs(context)
        if (now - p.getLong("last", 0L) < DAY_MS) return
        val reached = refresh(p, { id -> settings.getKey(id) }, now)
        if (reached > 0) p.edit().putLong("last", now).apply()
    }

    private val defaultHttp by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }

    /** Lists and checks every keyed provider; returns how many providers answered the list request. */
    internal fun refresh(prefs: SharedPreferences, keyFor: (String) -> String?, now: Long,
                         http: OkHttpClient = defaultHttp, chat: ChatClient = ChatClient()): Int {
        var reached = 0
        // Providers with no model list to read (Workers AI's OpenAI-compatible API has none): only the Arabic check of the chain.
        for (provider in PROBE_ONLY) {
            val key = keyFor(provider) ?: continue
            if (probeNew(prefs, provider, key, chat, now)) reached++ // counts only when the provider answered at all
        }
        for (provider in PROVIDERS) {
            val key = keyFor(provider) ?: continue
            val ids = fetch(http, provider, key) ?: continue
            reached++
            val listed = if (provider == "openrouter") ids.filter { it.endsWith(":free") } else ids
            prefs.edit().putStringSet("live:$provider", listed.toSet()).apply()
            applyStored(prefs, now)
            val gone = ModelChain.preferred(provider).filter { it !in listed }
            DiagLog.log("models", "$provider: ${ids.size} models listed" + if (listed.size < MIN_TRUSTED) " (too short to trust)"
                else if (gone.isEmpty()) ", every chain model is on the list" else ", not on the list any more: ${gone.joinToString(", ")}")
            if (provider != "gemini") probeNew(prefs, provider, key, chat, now)
        }
        return reached
    }

    private const val MIN_TRUSTED = 3

    private fun fetch(http: OkHttpClient, provider: String, key: String): List<String>? {
        val req = if (provider == "gemini")
            Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").header("x-goog-api-key", key).build()
        else Request.Builder().url("${ChatClient.endpoints.getValue(provider).baseUrl}/models").header("Authorization", "Bearer $key").build()
        return runCatching {
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) { DiagLog.log("models", "$provider: model list HTTP ${res.code}"); return@use null }
                KeyTester.parseModelIds(res.body?.string().orEmpty()).takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    /** One three-line Arabic request per chain model that has not passed (or failed within the last week) yet. */
    private fun probeNew(prefs: SharedPreferences, provider: String, key: String, chat: ChatClient, now: Long): Boolean {
        var answered = false
        for (model in ModelChain.alive(provider, ModelChain.preferred(provider))) {
            val id = "$provider/$model"
            if (prefs.getBoolean("ok:$id", false)) continue
            if (prefs.contains("bad:$id") && now - prefs.getLong("bad:$id", 0L) < REJECT_MS) continue
            val (status, text) = chat.askOnce(provider, key, model, ModelProbe.SYSTEM, ModelProbe.USER)
            if (status > 0) answered = true
            when (ModelProbe.verdict(status, text)) {
                ModelProbe.Verdict.OK -> { prefs.edit().putBoolean("ok:$id", true).remove("bad:$id").apply(); DiagLog.log("models", "$id: Arabic check passed") }
                ModelProbe.Verdict.BAD -> { prefs.edit().putLong("bad:$id", now).apply(); DiagLog.log("models", "$id: left out for a week (HTTP $status, ${text.replace(Regex("\\s+"), " ").take(80)})") }
                ModelProbe.Verdict.UNKNOWN -> DiagLog.log("models", "$id: no clear answer (HTTP $status), checked again another day")
            }
        }
        applyStored(prefs, now)
        return answered
    }
}
