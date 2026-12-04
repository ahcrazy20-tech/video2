package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubFlag
import com.ahcrazy.video2.core.dubbing.DubReview
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class DubReviewTest {
    private val rate = 24_000
    private fun tone(sec: Double, amp: Double = 8000.0, fadeOut: Boolean = true): ShortArray {
        val n = (sec * rate).toInt()
        return ShortArray(n) { i ->
            val fade = if (fadeOut) minOf(1.0, (n - i) / (rate * 0.1)) else 1.0
            (sin(2 * PI * 200 * i / rate) * amp * fade).toInt().toShort()
        }
    }
    private val text = "جملة عادية فيها كلام كفاية يتقال في ثانيتين تقريبا"

    @Test fun cleanLineHasNoFlags() = assertTrue(DubReview.assess(tone(3.0) + ShortArray(3000), rate, text, 4.0).isEmpty())

    @Test fun silenceIsFlagged() = assertEquals(setOf(DubFlag.SILENT), DubReview.assess(ShortArray(rate), rate, text, 3.0))

    @Test fun abruptEndIsCutOff() = assertTrue(DubFlag.CUT_OFF in DubReview.assess(tone(3.0, fadeOut = false), rate, text, 4.0))

    @Test fun tooShortForTheText() = assertTrue(DubFlag.TOO_SHORT in DubReview.assess(tone(0.3) + ShortArray(3000), rate, text, 4.0))

    @Test fun heavySpeedUpIsReportedButNotRedone() {
        val flags = DubReview.assess(tone(6.0) + ShortArray(3000), rate, text, 2.0)
        assertTrue(DubFlag.TOO_FAST in flags)
        assertTrue(DubReview.pickRedo(mapOf(1 to flags.filter { it == DubFlag.TOO_FAST }.toSet()), 5).isEmpty())
    }

    @Test fun redoBudgetKeepsWorstFirst() {
        val picked = DubReview.pickRedo(mapOf(1 to setOf(DubFlag.CUT_OFF), 2 to setOf(DubFlag.SILENT), 3 to setOf(DubFlag.CLIPPED)), 2)
        assertEquals(listOf(2, 1), picked)
    }
}
