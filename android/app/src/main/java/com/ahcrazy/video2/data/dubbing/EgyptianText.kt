package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.ArabicNumbers
import com.ahcrazy.video2.core.util.SubtitleText
import java.text.Normalizer

/** F5 and OmniVoice take plain Egyptian text, without Supertonic's proprietary language/reaction tags. */
internal object EgyptianText {
    fun prepare(text: String): String {
        val clean = SubtitleText.stripMarkup(text)
            .replace(Regex("<(?:laugh|sigh|breath)>"), "")
        return Normalizer.normalize(ArabicNumbers.spell(SupertonicText.arabicForSpeech(clean), egyptian = true), Normalizer.Form.NFC)
            .replace(Regex("\\s+"), " ").trim()
    }
}
