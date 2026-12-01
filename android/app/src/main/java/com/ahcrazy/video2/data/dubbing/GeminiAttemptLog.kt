package com.ahcrazy.video2.data.dubbing

/** What the last Gemini action on the dubbing sheet was, so "Retry now" can repeat it exactly. */
internal enum class GeminiRunKind { PREVIEW, SAVE, RESUME, RETRY_SKIPPED }

/** One visible line of the attempts log (a 503 retry, a key/model switch, a wait). */
internal data class GeminiAttempt(val atMs: Long, val event: GeminiRoutingEvent)

private const val MAX_ATTEMPTS = 12

/** Newest last; repeated identical events within a few seconds are folded away so the log stays readable. */
internal fun List<GeminiAttempt>.withEvent(event: GeminiRoutingEvent?, nowMs: Long): List<GeminiAttempt> {
    if (event == null) return this
    if (lastOrNull()?.takeIf { it.event == event && nowMs - it.atMs < 3_000 } != null) return this
    return (this + GeminiAttempt(nowMs, event)).takeLast(MAX_ATTEMPTS)
}

/** Short human line for one routing event. */
internal fun GeminiAttempt.describe(ar: Boolean): String = when (val e = event) {
    is GeminiRoutingEvent.Overloaded ->
        if (ar) "503 زحمة على ${e.model.id} (مفتاح ${e.key + 1}/${e.keyCount}) · بنعيد المحاولة" else "503 busy on ${e.model.id} (key ${e.key + 1}/${e.keyCount}) · retrying"
    is GeminiRoutingEvent.KeySwitched ->
        if (ar) "غيّرنا المفتاح ${e.from + 1} ← ${e.to + 1}" else "Switched key ${e.from + 1} → ${e.to + 1}"
    is GeminiRoutingEvent.Switched ->
        if (ar) "غيّرنا الموديل إلى ${e.alternate.id}" else "Switched model to ${e.alternate.id}"
    is GeminiRoutingEvent.Waiting ->
        if (ar) "استنينا ${e.seconds} ث (مفتاح ${e.keyIndex + 1}/${e.keyCount})" else "Waited ${e.seconds}s (key ${e.keyIndex + 1}/${e.keyCount})"
}

/** "2 دقيقة" style countdown for the soonest key coming out of cooldown; empty when nothing is parked. */
internal fun cooldownText(remainingMs: Long?, ar: Boolean): String {
    val ms = remainingMs?.takeIf { it > 0 } ?: return ""
    val minutes = (ms + 59_999) / 60_000
    val value = if (ms < 60_000) "${(ms + 999) / 1000} ${if (ar) "ثانية" else "s"}"
        else if (minutes < 120) "$minutes ${if (ar) "دقيقة" else "min"}"
        else "${(minutes + 59) / 60} ${if (ar) "ساعة" else "h"}"
    return if (ar) "كل المفاتيح في فترة انتظار. أقرب مفتاح يشتغل بعد $value، أو اضغط «جرّب دلوقتي»."
        else "All keys are cooling down. The soonest one is usable in $value, or tap “Retry now”."
}
