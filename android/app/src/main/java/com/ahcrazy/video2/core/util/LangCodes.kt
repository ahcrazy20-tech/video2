package com.ahcrazy.video2.core.util

import java.util.Locale

/**
 * Language codes the way video files write them (ISO 639-2 "eng", "ara", "fre"; BCP-47 "en-US"; "und" for unknown) reduced to the
 * two-letter code the rest of the app uses ("en", "ar", "fr"). Unknown or unsupported codes give "".
 */
object LangCodes {
    private val unknown = setOf("", "und", "zxx", "mis", "mul", "qaa", "unk", "unknown", "null")

    // Both the bibliographic ("fre") and terminological ("fra") forms are listed: files use either.
    private val threeToTwo = mapOf(
        "eng" to "en", "ara" to "ar", "fre" to "fr", "fra" to "fr", "ger" to "de", "deu" to "de", "spa" to "es", "ita" to "it",
        "por" to "pt", "rus" to "ru", "jpn" to "ja", "kor" to "ko", "chi" to "zh", "zho" to "zh", "tur" to "tr", "hin" to "hi",
        "per" to "fa", "fas" to "fa", "urd" to "ur", "dut" to "nl", "nld" to "nl", "pol" to "pl", "heb" to "he", "swe" to "sv",
        "ind" to "id", "tha" to "th", "vie" to "vi", "ukr" to "uk", "gre" to "el", "ell" to "el", "cze" to "cs", "ces" to "cs",
        "rum" to "ro", "ron" to "ro", "hun" to "hu", "dan" to "da", "nor" to "no", "nob" to "no", "fin" to "fi", "ben" to "bn",
        "may" to "ms", "msa" to "ms", "bul" to "bg", "hrv" to "hr", "srp" to "sr", "slo" to "sk", "slk" to "sk", "cat" to "ca",
        "tam" to "ta", "tel" to "te", "mar" to "mr", "kur" to "ku", "pus" to "ps", "amh" to "am", "swa" to "sw", "tgl" to "tl",
        "fil" to "tl", "alb" to "sq", "sqi" to "sq", "arm" to "hy", "hye" to "hy", "geo" to "ka", "kat" to "ka", "aze" to "az",
        "lit" to "lt", "lav" to "lv", "est" to "et", "slv" to "sl", "ice" to "is", "isl" to "is", "baq" to "eu", "eus" to "eu",
    )

    /** "eng" → "en", "en-US" → "en", "ARA" → "ar", "pt_BR" → "pt"; "und", "zxx", blank or anything unrecognised → "". */
    fun twoLetter(code: String?): String {
        val base = code.orEmpty().trim().lowercase(Locale.ROOT).split('-', '_').firstOrNull().orEmpty()
        if (base in unknown) return ""
        return when (base.length) {
            2 -> if (base.all { it in 'a'..'z' }) base else ""
            3 -> threeToTwo[base].orEmpty()
            else -> ""
        }
    }

    /** True when both codes name the same language ("eng" and "en-GB" do). Unknown never matches. */
    fun same(a: String?, b: String?): Boolean {
        val x = twoLetter(a)
        return x.isNotEmpty() && x == twoLetter(b)
    }
}
