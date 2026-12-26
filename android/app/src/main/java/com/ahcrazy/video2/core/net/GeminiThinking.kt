package com.ahcrazy.video2.core.net

import com.ahcrazy.video2.data.GeminiAttempt
import java.util.concurrent.ConcurrentHashMap

/**
 * How much Gemini 3 models think before a text answer. They think by default (3.8-flash and 3.6-flash medium, 3-flash-preview,
 * helium and hydrogen high) and it cannot be switched off; on the OpenAI-compatible endpoint `reasoning_effort` sets the level.
 * The dub's wording, meaning check, director and tone steps are short, rule-bound rewrites: they gain nothing from minutes of
 * thinking and a model that thinks long is what made them hit the time limit. The main translation keeps `medium`.
 * "low" is the one level every Gemini 3 text model accepts ("minimal" is refused by 3.8-flash).
 */
object GeminiThinking {
    const val LOW = "low"
    const val MEDIUM = "medium"

    /** The level for a stage: translation thinks a bit, the text steps around the dub think little. Null = leave the model's own default. */
    fun forStage(stage: UsageStage): String? = when (stage) {
        UsageStage.TRANSLATE -> MEDIUM
        UsageStage.REVIEW, UsageStage.DUB_ANALYSIS -> LOW
        else -> null
    }

    private val refused = ConcurrentHashMap.newKeySet<String>()

    /** A model that answered 400 to `reasoning_effort` (an older or non-thinking model) is asked without it from then on. */
    fun refusedBy(model: String): Boolean = model in refused
    fun markRefused(model: String) { refused += model }
    internal fun forgetRefusals() = refused.clear()

    /** A 400 whose text is about the thinking setting (and not, say, a rejected key): worth one more try without it. */
    fun isEffortRefusal(status: Int, body: String): Boolean =
        status == 400 && listOf("reasoning", "thinking", "effort").any { body.contains(it, ignoreCase = true) }
}

/** The plain words the diagnostics log uses for the dub's text requests (`text:` lines), so a slow or silent step names its cause. */
object TextTrace {
    /** An attempt slower than this is worth a line even when it worked. */
    const val SLOW_MS = 15_000L

    /** One line for a failed or slow Gemini attempt, or null for an ordinary success. */
    fun attempt(model: String, result: GeminiAttempt, ms: Long): String? {
        val secs = String.format(java.util.Locale.ROOT, "%.1f", ms / 1000.0)
        return when (result) {
            is GeminiAttempt.Text -> if (ms >= SLOW_MS) "gemini/$model answered slowly, $secs s" else null
            is GeminiAttempt.Error -> {
                if (result.blocked) return "gemini/$model refused this text in $secs s (Google's content filter, ${result.body.removePrefix(GeminiAttempt.BLOCKED_PREFIX).trim()})"
                val what = if (result.status == 0) "no answer" else "HTTP ${result.status}"
                "gemini/$model $what in $secs s: ${reason(result.body)}"
            }
        }
    }

    /** A provider that gave no usable answer to a dub text step. [reason] is the exception text, null when it just ran out of time. */
    fun noAnswer(provider: String, ms: Long, limitMs: Long, reason: String?, emptyReply: Boolean): String {
        val secs = String.format(java.util.Locale.ROOT, "%.0f", ms / 1000.0)
        val why = when {
            reason != null -> reason
            emptyReply -> "empty reply"
            else -> "no answer within ${limitMs / 1000} s"
        }
        return "$provider gave no answer after $secs s: ${reason(why)}"
    }

    /** `gemini x9, groq x1`: which providers have a key, so a missing one is seen at once. */
    fun providers(keyCounts: Map<String, Int>): String =
        keyCounts.filterValues { it > 0 }.entries.joinToString(", ") { "${it.key} x${it.value}" }.ifEmpty { "none" }

    /** Google's own error message when the body is JSON, else the body; one short line, never a key. */
    internal fun reason(body: String): String {
        val message = MESSAGE.find(body)?.groupValues?.get(1)
        return (message ?: body).replace(Regex("\\s+"), " ").trim().take(120).ifEmpty { "(no text)" }
    }

    private val MESSAGE = Regex("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
}
