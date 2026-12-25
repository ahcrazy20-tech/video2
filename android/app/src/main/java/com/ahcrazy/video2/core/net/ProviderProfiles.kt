package com.ahcrazy.video2.core.net

/**
 * What a provider's free tier can take in one request. Groq's free per-minute budget (8,000 tokens per model, answered with HTTP 413 when
 * a single request is over it) is smaller than one 40-line wording batch with its show background, so such a request never fits there
 * however often it is sent; it is left for providers that can take it and the caller is told, so it can ask again in smaller pieces.
 * Limits come from the providers' own rate-limit pages (Dec 2026); a provider not listed has no known request limit.
 */
object ProviderProfiles {
    /** Estimated tokens above which a request is not sent to this provider at all (a margin under the real limit). */
    fun maxRequestTokens(providerId: String): Int? = when (providerId) {
        "groq" -> 6_000
        else -> null
    }

    /** About one token per three characters: Arabic and mixed lines cost more tokens per character than plain English. */
    fun estimateTokens(system: String, user: String): Int = (system.length + user.length) / 3 + 1

    fun tooLarge(providerId: String, system: String, user: String): Boolean =
        maxRequestTokens(providerId)?.let { estimateTokens(system, user) > it } == true
}
