package com.ahcrazy.video2.core.net

/**
 * Google's content filter answering "I will not write this": an HTTP 200 with no text and a finish reason such as
 * `content_filter: PROHIBITED_CONTENT` (OpenAI-style endpoint) or `PROHIBITED_CONTENT` / `SAFETY` (Google's own endpoint).
 *
 * It is a decision about the TEXT, not a fault of the model or the key. So it is asked once, no other model or key is spent on the
 * same text, nothing is benched, and the user decides what happens to those lines (another provider, or leave them as they are).
 */
object GeminiRefusal {
    // The specific reason first: "content_filter: PROHIBITED_CONTENT" is reported as PROHIBITED_CONTENT.
    private val codes = listOf("PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "SAFETY", "content_filter")

    /** The filter's own word for a refusal when [finishReason] is one, or null for any other ending (stop, length, recitation ...). */
    fun code(finishReason: String?): String? = finishReason?.let { r -> codes.firstOrNull { r.contains(it, ignoreCase = true) } }

    /** Google's own endpoint: a refused question has a [blockReason] and no answer at all, a refused answer has a [finishReason]. */
    fun native(finishReason: String?, blockReason: String?): String? = blockReason?.takeIf { it.isNotBlank() } ?: code(finishReason)

    private const val PAUSED = "جمناي رفض يترجم"

    /** The job card of a translation that waits for the user's choice about [lines] refused lines (of [total]). [other] = why the other providers did not take them. */
    fun pausedMessage(lines: Int, total: Int, code: String, other: String? = null): String =
        "$PAUSED $lines سطر من $total (فلتر المحتوى عند جوجل: $code). اللي اتترجم محفوظ. " +
            (if (other.isNullOrBlank()) "" else "المزودين التانيين كمان ما ترجموهمش (${other.take(120)}). ") +
            "الاستئناف غالبًا هيترفض تاني: دوس «كمّل بـ Groq»، أو «خلّص من غيرهم» والسطور دي تفضل بلغتها الأصلية."

    /** True for the text of [pausedMessage]: the card then also offers to finish without the refused lines. */
    fun isPaused(message: String?): Boolean = message?.startsWith(PAUSED) == true

    /** Added to the finished job's note when the user chose to leave [lines] refused lines untranslated. */
    fun leftNote(lines: Int): String = "$lines سطر اتسابوا بلغتهم الأصلية لأن جوجل رفضت تترجمهم"
}
