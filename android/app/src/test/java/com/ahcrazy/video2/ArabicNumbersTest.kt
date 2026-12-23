package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.ArabicNumbers
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.withSpelledNumbers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArabicNumbersTest {
    private fun msa(n: Long) = ArabicNumbers.cardinal(n)
    private fun egy(n: Long) = ArabicNumbers.cardinal(n, egyptian = true)

    @Test fun smallNumbersInStandardArabic() {
        assertEquals("صفر", msa(0)); assertEquals("سبعة", msa(7)); assertEquals("عشرة", msa(10))
        assertEquals("أحد عشر", msa(11)); assertEquals("تسعة عشر", msa(19))
        assertEquals("عشرين", msa(20)); assertEquals("واحد وعشرين", msa(21)); assertEquals("تسعة وتسعين", msa(99))
    }

    @Test fun hundredsAndThousands() {
        assertEquals("مئة", msa(100)); assertEquals("مئة وواحد", msa(101)); assertEquals("مئتين وخمسة عشر", msa(215))
        assertEquals("تسعمئة وتسعة وتسعين", msa(999))
        assertEquals("ألف", msa(1000)); assertEquals("ألفين", msa(2000)); assertEquals("ثلاثة آلاف", msa(3000))
        assertEquals("عشرة آلاف", msa(10_000)); assertEquals("أحد عشر ألف", msa(11_000))
        assertEquals("ألفين وأربعة وعشرين", msa(2024)); assertEquals("مئة ألف", msa(100_000))
        assertEquals("ألف ومئتين وأربعة وثلاثين", msa(1234))
    }

    @Test fun millionsAndBillions() {
        assertEquals("مليون", msa(1_000_000)); assertEquals("مليونين وخمسمئة ألف", msa(2_500_000))
        assertEquals("ثلاثة ملايين", msa(3_000_000)); assertEquals("خمسة مليارات", msa(5_000_000_000))
        assertEquals("مليار ومليون وألف وواحد", msa(1_001_001_001))
        assertNull(msa(1_000_000_000_000)); assertNull(msa(-1))
    }

    @Test fun egyptianForms() {
        assertEquals("اتناشر", egy(12)); assertEquals("تلتمية", egy(300)); assertEquals("ميتين", egy(200))
        assertEquals("ألفين واربعة وعشرين", egy(2024)); assertEquals("تلات تلاف", egy(3000))
        assertEquals("خمس ملايين", egy(5_000_000))
    }

    @Test fun numbersInsideTextAreWrittenOut() {
        assertEquals("عنده ثلاثين سنة", ArabicNumbers.spell("عنده 30 سنة"))
        assertEquals("عنده ثلاثين سنة", ArabicNumbers.spell("عنده ٣٠ سنة"))
        assertEquals("في سنة ألفين وأربعة وعشرين", ArabicNumbers.spell("في سنة 2024"))
        assertEquals("ألف ومئتين وأربعة وثلاثين جنيه", ArabicNumbers.spell("1,234 جنيه"))
        assertEquals("مفيش أرقام هنا", ArabicNumbers.spell("مفيش أرقام هنا"))
    }

    @Test fun percentDecimalsMoneyAndTime() {
        assertEquals("خمسين بالمئة", ArabicNumbers.spell("50%"))
        assertEquals("خمسين في المية", ArabicNumbers.spell("50%", egyptian = true))
        assertEquals("ثلاثة فاصلة خمسة", ArabicNumbers.spell("3.5"))
        assertEquals("ثلاثة فاصلة صفر خمسة", ArabicNumbers.spell("3.05"))
        assertEquals("عشرين دولار", ArabicNumbers.spell("$20")); assertEquals("عشرين دولار", ArabicNumbers.spell("20 $"))
        assertEquals("الساعة عشرة وثلاثين", ArabicNumbers.spell("الساعة 10:30"))
        assertEquals("الساعة تسعة", ArabicNumbers.spell("الساعة 9:00"))
    }

    @Test fun idsPhoneNumbersAndCodesAreNotReadAsOneNumber() {
        assertEquals("صفر واحد صفر واحد اثنين ثلاثة", ArabicNumbers.spell("010123"))
        assertEquals("COVID-19 و4K و B52", ArabicNumbers.spell("COVID-19 و4K و B52"))
        assertEquals("واحد اثنين ثلاثة أربعة خمسة ستة سبعة ثمانية تسعة صفر واحد اثنين ثلاثة", ArabicNumbers.spell("1234567890123"))
    }

    @Test fun onlyArabicPlansAreChanged() {
        val plan = DubPlan(listOf(DubLine(1, 0, 24_000, "عنده 30 سنة"), DubLine(2, 24_000, 48_000, "بدون")), 48_000)
        assertEquals("عنده ثلاثين سنة", plan.withSpelledNumbers("ar").lines[0].text)
        assertEquals("بدون", plan.withSpelledNumbers("ar-EG").lines[1].text)
        assertEquals("عنده 30 سنة", plan.withSpelledNumbers("en").lines[0].text)
        assertEquals("عنده 30 سنة", plan.withSpelledNumbers(null).lines[0].text)
    }
}
