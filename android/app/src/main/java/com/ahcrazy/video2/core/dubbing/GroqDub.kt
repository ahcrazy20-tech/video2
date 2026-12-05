package com.ahcrazy.video2.core.dubbing

/** Groq's Orpheus text-to-speech accepts about 200 characters per request. */
internal const val GROQ_MAX_CHARS = 190

internal data class GroqVoiceSet(val model: String, val masculine: List<String>, val feminine: List<String>)

internal val groqArabicVoices = GroqVoiceSet("canopylabs/orpheus-arabic-saudi",
    listOf("abdullah", "fahad", "sultan"), listOf("lulwa", "noura", "aisha"))
internal val groqEnglishVoices = GroqVoiceSet("canopylabs/orpheus-v1-english",
    listOf("austin", "daniel", "troy"), listOf("autumn", "diana", "hannah"))

internal fun isMostlyArabic(text: String): Boolean {
    val letters = text.count { it.isLetter() }
    if (letters == 0) return false
    return text.count { it in '؀'..'ۿ' || it in 'ݐ'..'ݿ' } * 2 >= letters
}

private val htmlTag = Regex("</?[A-Za-z][^<>]*>")
private val spaces = Regex("\\s+")
internal fun groqSpeechText(text: String): String = Pronunciation.apply(text.replace(htmlTag, "").replace(spaces, " ").trim())

/**
 * Split on sentence marks first, then commas, then spaces, so every piece fits one request and
 * no word is cut. Joining the pieces (with spaces) gives back the original words in order.
 */
internal fun groqChunks(text: String, max: Int = GROQ_MAX_CHARS): List<String> {
    require(max >= 20)
    val clean = groqSpeechText(text)
    if (clean.isEmpty()) return emptyList()
    val out = mutableListOf<String>()
    var rest = clean
    while (rest.length > max) {
        val window = rest.substring(0, max + 1)
        var cut = window.lastIndexOfAny(charArrayOf('.', '!', '?', '؟', '。', '…'))
        if (cut < max / 3) cut = window.lastIndexOfAny(charArrayOf(',', '،', ';', '؛', ':'))
        if (cut < max / 3) cut = window.lastIndexOf(' ')
        val end = if (cut < max / 3) max else cut + 1 // no good boundary: hard cut
        out += rest.substring(0, end).trim()
        rest = rest.substring(end).trim()
    }
    if (rest.isNotEmpty()) out += rest
    return out.filter { it.isNotEmpty() }
}

/**
 * Same register as the Gemini casting (male stays male, female stays female). Different speakers of the same
 * register get different Groq voices where possible, and a speaker keeps the same voice for the whole file.
 */
internal fun groqVoiceFor(direction: GeminiDirection, cue: Int, arabic: Boolean): Pair<String, String> {
    val set = if (arabic) groqArabicVoices else groqEnglishVoices
    val speaker = direction.matches.getValue(cue).speaker
    val character = direction.cast.first { it.id == speaker }
    val feminine = character.preset.register == GeminiRegister.FEMININE
    val sameRegister = direction.cast.filter { (it.preset.register == GeminiRegister.FEMININE) == feminine }.map { it.id }.sorted()
    val voices = if (feminine) set.feminine else set.masculine
    return set.model to voices[sameRegister.indexOf(speaker).coerceAtLeast(0) % voices.size]
}
