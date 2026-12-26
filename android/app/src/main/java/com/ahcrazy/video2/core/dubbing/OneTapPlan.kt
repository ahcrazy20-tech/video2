package com.ahcrazy.video2.core.dubbing

import com.ahcrazy.video2.core.model.TranslationPhase

/** What a translation job's phase means for a dub that waits for it. */
enum class CaptionWait { KEEP_WAITING, READY, STOPPED }

/** The decisions of the one-tap dub ("dub this video now"), kept pure so they can be tested. */
object OneTapPlan {
    /** The dub speaks the translation: a video with no translated captions file on disk must be transcribed and translated first. */
    fun needsTranslation(subtitleFiles: Map<String, String>, exists: (String) -> Boolean): Boolean =
        subtitleFiles["target"]?.takeIf { it.isNotBlank() }?.let(exists) != true

    /** The translation of a dub is written in the dialect the dub voices speak: Egyptian when the Gemini voices were asked for Egyptian. */
    fun arabicStyleId(egyptianVoices: Boolean): String = if (egyptianVoices) "egyptian" else "msa"

    /** DONE goes on to the dub; a paused, failed, cancelled or vanished job ends it (the card in the translation screen offers Resume). */
    fun wait(phase: TranslationPhase?): CaptionWait = when (phase) {
        TranslationPhase.DONE -> CaptionWait.READY
        null, TranslationPhase.FAILED, TranslationPhase.CANCELLED, TranslationPhase.PAUSED -> CaptionWait.STOPPED
        else -> CaptionWait.KEEP_WAITING
    }
}
