package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.ArabicNumbers
import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.dubbing.DubVoice
import com.ahcrazy.video2.core.dubbing.DubVoices
import com.ahcrazy.video2.core.dubbing.GeminiReaction
import com.ahcrazy.video2.core.util.SubtitleText
import java.text.Normalizer

/** Text rules of the Supertonic model (a port of the publisher's own preprocessing). */
internal object SupertonicText {
    /** Languages the dub can ask this model for; anything else is sent as "na" (unknown). */
    private val languages = setOf("ar", "en", "fr", "es", "de", "it", "pt", "tr")

    fun catalog(ready: Boolean): DubVoices = DubVoices(languages.sorted().flatMap { language ->
        (1..5).flatMap { number ->
            listOf("M" to false, "F" to true).map { (prefix, feminine) ->
                val id = "$prefix$number"
                DubVoice(id, language, false, !ready, 500, 100, DubProvider.SUPERTONIC,
                    "${if (feminine) "Female" else "Male"} $number", "${if (feminine) "صوت نسائي" else "صوت رجالي"} $number")
            }
        }
    }, "M1", engineLabel = "Supertonic 3")

    fun prepare(text: String, language: String): String {
        // Subtitle formatting ({\an8}, <i>) would otherwise be read out; the model's own tags (<laugh>) are not touched.
        // Numbers are written out for Arabic (the model reads digits badly): "30" -> "ثلاثين".
        val plain = SubtitleText.stripMarkup(text).let { if (language == "ar") ArabicNumbers.spell(arabicForSpeech(it)) else it }
        var t = Normalizer.normalize(plain, Normalizer.Form.NFKD)
        val out = StringBuilder(t.length)
        var i = 0
        while (i < t.length) {
            val cp = t.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp >= 0x1F000 || cp in 0x2600..0x27BF -> {}
                cp == 0x2013 || cp == 0x2014 || cp == 0x2011 -> out.append('-')
                cp == 0x201C || cp == 0x201D -> out.append('"')
                cp == 0x2018 || cp == 0x2019 || cp == 0x00B4 || cp == '`'.code -> out.append('\'')
                cp.toChar() in "_[]|/#\\♪" -> out.append(' ')
                else -> out.appendCodePoint(cp)
            }
        }
        t = out.toString().replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) t = "."
        if (t.last() !in ".!?;:,'\")]}…。>؟؛،") t += "."
        val code = language.takeIf { it in languages } ?: "na"
        return "<$code>$t</$code>"
    }

    /** Preserve the user's Egyptian wording. Only unambiguous, unvowelled dialect words get a light pronunciation hint. */
    private val egyptianHints = mapOf("مش" to "مِش", "فين" to "فِين", "ليه" to "لِيه", "إزاي" to "إِزَّاي")
    private val word = Regex("[\\p{L}\\p{M}]+")
    internal fun arabicForSpeech(text: String): String {
        val clean = text.replace("ـ", "").filterNot { Character.getType(it) == Character.FORMAT.toInt() }
            .replace('؟', '?').replace('؛', ';').replace('،', ',')
        return word.replace(clean) { m -> egyptianHints[m.value] ?: m.value }
    }

    /** Known subtitle sound events: never read English stage directions aloud in an Arabic dub. */
    private val stage = Regex("\\[([^\\]\\r\\n]+)\\]")
    internal fun dialogue(text: String): String = stage.replace(text) { m ->
        when (m.groupValues[1].trim().lowercase(java.util.Locale.ROOT)) {
            "laugh", "laughs", "laughter", "giggles", "chuckles", "ضحك", "يضحك", "تضحك" -> "<laugh>"
            "sigh", "sighs", "يتنهد", "تتنهد", "تنهد" -> "<sigh>"
            "gasp", "gasps", "breath", "breathing", "تنفس" -> "<breath>"
            "music", "applause", "silence", "noise", "singing", "موسيقى", "تصفيق", "صمت", "ضوضاء" -> ""
            else -> m.value
        }
    }.trim()

    /** Adds the model's sound tag for a laugh, sigh or breath the analysis heard on this line. */
    fun withReaction(text: String, reaction: GeminiReaction?, first: Boolean): String {
        val tag = when (reaction) {
            GeminiReaction.LAUGH, GeminiReaction.CHUCKLE -> "<laugh>"
            GeminiReaction.SIGH, GeminiReaction.YAWN -> "<sigh>"
            GeminiReaction.GASP -> "<breath>"
            else -> return text
        }
        return if (first) "$tag $text" else "$text $tag"
    }

    /** M1–M5 or F1–F5: speakers of one gender get different voices, in speaker order. */
    fun voiceName(feminine: Boolean, speaker: Int, sameGender: List<Int>): String =
        (if (feminine) "F" else "M") + (sameGender.sorted().indexOf(speaker).coerceAtLeast(0) % 5 + 1)
}
