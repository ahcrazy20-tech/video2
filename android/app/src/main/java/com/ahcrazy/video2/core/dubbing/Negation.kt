package com.ahcrazy.video2.core.dubbing

/**
 * Does a spoken line say "no"/"not"? A rewrite or a shortening that turns a refusal into an agreement (or the other way round)
 * is the worst thing a dubbed line can do, and the length/tag checks never see it ("لا، لن أذهب معك" -> "أيوه هاجي معاك" passed them).
 * Deliberately a loose detector: a line is refused only when exactly one of the two versions has a negation, and a refused
 * rewrite just leaves the plain translation in place, so a false alarm costs a nicer wording, never a wrong meaning.
 * Arabic (every dialect) and English; other languages are not judged.
 */
internal object Negation {
    private val arabicWords = setOf(
        "لا", "لن", "لم", "ليس", "ليست", "ليسوا", "ليسا", "لست", "لسنا", "لستم", "لستن", "مش", "موش", "مو", "ماكو", "مافي", "مفيش", "كلا", "ابدا")
    // "ما" is a negation in Gulf and a question word ("ما هذا؟") elsewhere: a few question phrases are told apart.
    private val questionAfterMa = setOf("هو", "هي", "هذا", "هذه", "هذي", "ذلك", "ذا", "اسم", "اسمك", "رأيك", "رايك", "معنى", "سبب", "الذي", "التي", "الفرق", "حدث", "يحدث")
    private val englishWords = setOf("no", "not", "never", "nothing", "nobody", "none", "cannot", "neither", "nor", "nope", "dont", "cant", "wont",
        "isnt", "arent", "wasnt", "werent", "didnt", "doesnt", "couldnt", "wouldnt", "shouldnt", "havent", "hasnt", "hadnt")
    private val tashkeel = Regex("[\\u064B-\\u0652\\u0640]")
    private val splitter = Regex("[^\\p{L}\\p{N}']+")

    private fun tokens(text: String) = tashkeel.replace(text, "").lowercase()
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').split(splitter).filter { it.isNotEmpty() }

    private fun arabicNegation(tokens: List<String>): Boolean {
        for ((i, t) in tokens.withIndex()) {
            if (t in arabicWords) return true
            // Egyptian/Levantine circumfix: "ما" + verb + "ش" (معرفش، ماجاش، مقدرتش، معنديش، مفيش).
            if (t.length >= 4 && t.last() == 'ش' && t.first() == 'م') return true
            if (t == "ما" && tokens.getOrNull(i + 1).let { it == null || it !in questionAfterMa }) return true
        }
        return false
    }

    private fun englishNegation(tokens: List<String>): Boolean =
        tokens.any { it in englishWords || (it.endsWith("n't") && it.length > 3) || it == "ain't" }

    private fun isArabic(text: String) = text.count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.ARABIC } * 2 > text.count { it.isLetter() }
    private fun isLatin(text: String) = text.count { it in 'a'..'z' || it in 'A'..'Z' } * 2 > text.count { it.isLetter() }

    /** True when the line says no/not; false for a line without one and for languages that are not judged. */
    fun says(text: String): Boolean = when {
        isArabic(text) -> arabicNegation(tokens(text))
        isLatin(text) -> englishNegation(tokens(text))
        else -> false
    }

    /** True when [after] has a negation that [before] does not, or lost the one it had. */
    fun flipped(before: String, after: String): Boolean {
        val letters = (before.any { it.isLetter() } && after.any { it.isLetter() })
        if (!letters) return false
        val sameKind = (isArabic(before) && isArabic(after)) || (isLatin(before) && isLatin(after))
        return sameKind && says(before) != says(after)
    }
}
