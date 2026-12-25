package com.ahcrazy.video2.core.net

import com.ahcrazy.video2.core.dubbing.isMostlyArabic
import com.ahcrazy.video2.core.util.SubtitleText

/**
 * The three-line Arabic check a model passes once before the app relies on it for wording: a model that is not on the provider's list,
 * answers with something that is not Arabic, or only returns an error for a model-specific reason is left out of the chain for a week
 * instead of silently costing a request (and a wait) in every dub step.
 */
object ModelProbe {
    const val SYSTEM = "Translate each numbered line into colloquial Egyptian Arabic. Reply with the same numbers, one line each, and nothing else."
    const val USER = "1. Where are you going?\n2. I don't know what happened.\n3. Wait for me outside."

    enum class Verdict { OK, BAD, UNKNOWN }

    /** A usable answer: at least three lines, mostly Arabic letters (a reasoning model's thinking block is not counted). */
    fun looksArabic(reply: String): Boolean {
        val text = SubtitleText.stripReasoning(reply)
        val lines = text.lines().filter { it.isNotBlank() }
        return lines.size >= 3 && isMostlyArabic(text)
    }

    /**
     * [status] 0 means a network failure. Only things that say something about THIS model count against it; a limit, a busy server,
     * a rejected key or a lost connection says nothing and the model is checked again on another day.
     */
    fun verdict(status: Int, body: String): Verdict = when {
        status in 200..299 -> if (looksArabic(body)) Verdict.OK else Verdict.BAD
        status == 404 || status == 410 -> Verdict.BAD
        (status == 400 || status == 413) && ModelChain.isAboutTheModel(body) -> Verdict.BAD
        else -> Verdict.UNKNOWN
    }
}
