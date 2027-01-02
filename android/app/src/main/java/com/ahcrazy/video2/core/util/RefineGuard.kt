package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.dubbing.Negation

/**
 * Safety guard for speech-to-text proofreading (`refine`): keeps only corrections that preserve
 * numbers, negation meaning, sound tags (`[laughs]`, `♪`), and sensible length.
 */
object RefineGuard {
    private val tagRegex = Regex("""\[[^\]]*]""")

    fun accept(original: String, refined: String): Boolean {
        val orig = original.trim()
        val rev = refined.trim()
        if (rev.isEmpty() || rev == orig) return false
        if (rev.contains('\n')) return false
        // Preserve sound tags and singing markers exactly.
        if (tagRegex.findAll(orig).map { it.value }.toList() != tagRegex.findAll(rev).map { it.value }.toList()) return false
        if (orig.contains('♪') != rev.contains('♪')) return false
        // Preserve digits and negation polarity.
        if (TranslationReview.digits(orig) != TranslationReview.digits(rev)) return false
        if (Negation.flipped(orig, rev)) return false
        val ratio = rev.length.toDouble() / orig.length.coerceAtLeast(1)
        return ratio in 0.5..2.0
    }
}
