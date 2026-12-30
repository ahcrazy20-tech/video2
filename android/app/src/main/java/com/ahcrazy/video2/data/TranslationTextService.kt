package com.ahcrazy.video2.data

import android.content.SharedPreferences
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.GeminiThinking
import com.ahcrazy.video2.core.net.ModelFamily
import com.ahcrazy.video2.core.net.ModelUsage
import com.ahcrazy.video2.core.net.ProviderAnswer
import com.ahcrazy.video2.core.net.ProviderProfiles
import com.ahcrazy.video2.core.net.TextRouting
import com.ahcrazy.video2.core.net.TextStage
import com.ahcrazy.video2.core.net.TextTrace
import com.ahcrazy.video2.core.net.TranslateClient
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.core.util.SubtitleText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Provider selection, deadlines and request metadata are independent of subtitle job storage and UI. */
internal class TranslationTextService(
    private val settings: AppSettings, private val chat: ChatClient,
    private val translator: TranslateClient, private val geminiHealth: SharedPreferences
) {
    /** Gemini goes through the key-rotating router (when it has keys); every other provider uses the plain chat client. [usage] learns which model answered. */
    fun chatVia(id: String, key: String, system: String, user: String,
                        router: GeminiTranslateRouter? = null, usage: ModelUsage? = null): String {
        val r = router ?: if (id == "gemini") translator.geminiRouter(geminiHealth, stage = UsageStage.REVIEW) else null
        if (r != null && r.hasKeys) return r.run(system, user).also { usage?.used("gemini", it.model) }.text
        return chat.chatKeys(id, settings.getKeys(id).ifEmpty { listOf(key) }, system, user, usage = usage)
    }

    /**
     * One text request to the first language model that answers, in the order of [TextRouting] for the [stage] (a meaning check
     * prefers a provider whose model family is not [avoidFamily], the family of the model that wrote what it judges).
     * Null when no key is saved or every provider failed, so callers can simply keep their original text.
     */
    suspend fun askAnyChat(system: String, user: String, stage: TextStage = TextStage.WORDING,
                                    avoidFamily: String? = null): String? = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val keyed = ChatClient.endpoints.keys.filter { settings.hasKey(it) }
        logTextProviders(keyed)
        // Only the requesting batch owns its answer metadata; no global "last answer" state.
        val notes = ctx[TextAskNotes]
        notes?.reset()
        for (id in TextRouting.order(keyed, stage, avoidFamily)) {
            ctx.ensureActive()
            // A request over a provider's per-request limit (Groq's free minute budget) can never work there: skip it and say so.
            if (ProviderProfiles.tooLarge(id, system, user)) {
                notes?.sizeSkipped = true
                com.ahcrazy.video2.data.DiagLog.log("text", "$id skipped: this request is about ${ProviderProfiles.estimateTokens(system, user)} tokens, " +
                    "over its ${ProviderProfiles.maxRequestTokens(id)} token limit")
                continue
            }
            // Gemini's router waits (up to 35 min) when every key rests; a dub's text steps must not sit there, so a resting
            // Gemini is skipped for a few minutes and every request goes straight to the other providers.
            if (id == "gemini" && System.currentTimeMillis() < geminiTextSkipUntil) continue
            val key = settings.getKey(id) ?: continue
            val r = askOne(id, key, system, user, ASK_ANY_TIMEOUT_MS, GeminiThinking.LOW)
            if (r.text != null) {
                notes?.family = ModelFamily.of(id, r.model)
                com.ahcrazy.video2.data.DiagLog.log("text", "${stage.name.lowercase()}: ${id}${r.model?.let { "/$it" }.orEmpty()} answered in ${r.ms / 1000} s")
                return@withContext r.text
            }
            com.ahcrazy.video2.data.DiagLog.log("text", TextTrace.noAnswer(id, r.ms, ASK_ANY_TIMEOUT_MS, r.failure, r.emptyReply))
            // A refusal by the content filter is about this text only: the next request may go to Gemini as usual.
            if (id == "gemini" && !r.refused) geminiTextSkipUntil = System.currentTimeMillis() + GEMINI_TEXT_SKIP_MS
        }
        null
    }

    /**
     * One request to one provider, with the dub text steps' settings: the limit interrupts the blocking request chain (see
     * BlockingDeadline; a plain withTimeoutOrNull only returned after it ended), Gemini thinks as little as [effort] says and a
     * hanging Gemini attempt is cut after 45 s so the next model or key runs. A reasoning model's `<think>` block is not part of the answer.
     */
    private suspend fun askOne(id: String, key: String, system: String, user: String, limitMs: Long, effort: String): ProviderAnswer {
        var failure: String? = null
        var refused = false
        val usage = ModelUsage()
        val started = System.nanoTime()
        val reply = com.ahcrazy.video2.core.util.BlockingDeadline.run(limitMs) { inner ->
            val router = if (id == "gemini") translator.geminiRouter(geminiHealth, check = { inner.ensureActive() }, stage = UsageStage.REVIEW,
                effort = effort, attemptTimeoutMs = TEXT_ATTEMPT_TIMEOUT_MS,
                trace = { line -> com.ahcrazy.video2.data.DiagLog.log("text", line) }) else null
            runCatching { chatVia(id, key, system, user, router, usage) }
                .onFailure {
                    if (it is kotlin.coroutines.cancellation.CancellationException || it is InterruptedException) throw it
                    refused = it is GeminiRefusedException
                    failure = it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName
                }.getOrNull()
        }
        val answer = reply?.let { SubtitleText.stripReasoning(it) }?.takeIf { it.isNotBlank() }
        return ProviderAnswer(answer, usage.last?.second, (System.nanoTime() - started) / 1_000_000L, failure, emptyReply = reply != null && answer == null, refused = refused)
    }

    /** Asks ONE provider (no fallback, no size skip, thinking as in a real translation): for the side-by-side model comparison. */
    suspend fun askProvider(id: String, system: String, user: String, limitMs: Long = 120_000L): ProviderAnswer = withContext(Dispatchers.IO) {
        val key = settings.getKey(id) ?: return@withContext ProviderAnswer(null, null, 0L, "no key saved")
        askOne(id, key, system, user, limitMs, GeminiThinking.MEDIUM)
    }

    /** At most every 10 minutes: which providers have how many keys, so a provider with no key is visible in the log. */
    private fun logTextProviders(ids: List<String>) {
        val now = System.currentTimeMillis()
        if (now < textProvidersLoggedUntil) return
        textProvidersLoggedUntil = now + 10 * 60_000L
        com.ahcrazy.video2.data.DiagLog.log("text", "providers with a key: " +
            TextTrace.providers(ids.associateWith { settings.getKeys(it).size }))
    }
    @Volatile private var textProvidersLoggedUntil = 0L

    /** Until when [askAnyChat] does not try Gemini (it just failed or timed out). */
    @Volatile private var geminiTextSkipUntil = 0L

}

/** Per-batch metadata: parallel text requests cannot change another batch's model family or size decision. */
internal class TextAskNotes : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    @Volatile var family: String? = null
    @Volatile var sizeSkipped = false
    fun reset() { family = null; sizeSkipped = false }
    companion object Key : kotlin.coroutines.CoroutineContext.Key<TextAskNotes>
}

private const val ASK_ANY_TIMEOUT_MS = 100_000L
private const val TEXT_ATTEMPT_TIMEOUT_MS = 45_000L
private const val GEMINI_TEXT_SKIP_MS = 10 * 60_000L
