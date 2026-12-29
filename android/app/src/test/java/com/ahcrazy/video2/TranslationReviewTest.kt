package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.TranslationReview
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationReviewTest {
    @Test fun aNameFixIsAccepted() {
        assertTrue(TranslationReview.accept("Mohamed came at 5", "محمد جه الساعة 5", "مُحمد جه الساعة 5"))
    }

    @Test fun changedNumbersAreRejected() {
        assertFalse(TranslationReview.accept("He paid 50", "دفع 50", "دفع 500"))
    }

    @Test fun unchangedBlankOrRunawayLinesAreRejected() {
        assertFalse(TranslationReview.accept("Hi", "أهلا", "أهلا"))
        assertFalse(TranslationReview.accept("Hi", "أهلا", " "))
        assertFalse(TranslationReview.accept("Hi", "أهلا", "أهلا أهلا أهلا أهلا أهلا أهلا أهلا أهلا أهلا أهلا"))
    }

    @Test fun promptKeepsTheNumberingAndSourcePairing() {
        val text = TranslationReview.user(listOf("a", "b"), listOf("أ", "ب"))
        assertTrue(text.startsWith("1. a || أ"))
        assertTrue(text.contains("\n2. b || ب"))
    }

    @Test fun amountsKeepTheirBoundariesAndAcceptArabicNumerals() {
        assertFalse(TranslationReview.accept("12 and 34", "12 و 34", "رقم 1234"))
        assertFalse(TranslationReview.accept("pay 2.5", "ادفع 2.5", "ادفع 25"))
        assertTrue(TranslationReview.accept("pay 2.5", "ادفع 2.5", "ادفع ٢٫٥"))
    }
}
