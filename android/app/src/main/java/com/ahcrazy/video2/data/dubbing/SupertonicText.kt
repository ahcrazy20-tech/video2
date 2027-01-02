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

    /** Preserve the user's Egyptian wording. High-frequency unvowelled dialect words get light pronunciation hints. */
    private val egyptianHints = mapOf(
        "مش" to "مِش", "فين" to "فِين", "ليه" to "لِيه", "إزاي" to "إِزَّاي",
        "إيه" to "إِيه", "كده" to "كِدَه", "كدا" to "كِدَا", "ده" to "دَه", "دي" to "دِي", "دول" to "دُول",
        "عشان" to "عَشَان", "علشان" to "عَلَشَان", "دلوقتي" to "دِلْوَقْتِي", "دلوقت" to "دِلْوَقْت",
        "عايز" to "عَايِز", "عايزة" to "عَايْزَة", "عايزين" to "عَايْزِين", "عاوز" to "عَاوِز",
        "لسه" to "لِسَّه", "لسة" to "لِسَّة", "مفيش" to "مَفِيش", "مفيهاش" to "مَفِيهَاش",
        "بتاع" to "بِتَاع", "بتاعة" to "بِتَاعِة", "بتوع" to "بِتُوع",
        "إحنا" to "إِحْنَا", "هما" to "هُمَّا", "هم" to "هُمّ", "مين" to "مِين", "امتى" to "إِمْتَى", "إمتى" to "إِمْتَى",
        "يلا" to "يَلَّا", "معلش" to "مَعْلِشّ", "برضو" to "بَرْضُو", "برضه" to "بَرْضُه",
        "أوي" to "أَوِي", "قوي" to "أَوِي", "خالص" to "خَالِص", "طيب" to "طَيِّب",
        "يعني" to "يَعْنِي", "بجد" to "بِجَدّ", "أصلا" to "أَصْلاً", "أصلاً" to "أَصْلاً",
        "خلاص" to "خَلَاص", "تاني" to "تَانِي", "كمان" to "كَمَان", "كفاية" to "كِفَايَة",
        "لازم" to "لَازِم", "ممكن" to "مُمْكِن", "أكيد" to "أَكِيد", "طبعا" to "طَبْعاً", "طبعاً" to "طَبْعاً",
        "شوية" to "شُوَيَّة", "كتير" to "كِتِير", "حاجة" to "حَاجَة", "معرفش" to "مَعْرَفْش",
        "مقدرتش" to "مَقْدَرْتِش", "أصل" to "أَصْل", "بس" to "بَسّ", "اللي" to "الْلِي", "لما" to "لَمَّا",
        "عادي" to "عَادِي", "ماشي" to "مَاشِي", "بص" to "بُصّ", "اسمع" to "اِسْمَع", "استنى" to "اِسْتَنَّى"
    )
    private val abbrMap = listOf(
        Regex("""\bDr\.\s*""", RegexOption.IGNORE_CASE) to "دكتور ",
        Regex("""\bMr\.\s*""", RegexOption.IGNORE_CASE) to "مستر ",
        Regex("""\bMrs\.\s*""", RegexOption.IGNORE_CASE) to "مسز ",
        Regex("""\bOK\b""", RegexOption.IGNORE_CASE) to "أوكي"
    )
    private val word = Regex("[\\p{L}\\p{M}]+")
    internal fun arabicForSpeech(text: String): String {
        var clean = text.replace("ـ", "").filterNot { Character.getType(it) == Character.FORMAT.toInt() }
            .replace('؟', '?').replace('؛', ';').replace('،', ',')
        for ((rx, rep) in abbrMap) clean = rx.replace(clean, rep)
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
