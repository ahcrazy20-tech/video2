package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.LocalNeuralPhrasing
import com.ahcrazy.video2.data.dubbing.SupertonicEngine
import com.ahcrazy.video2.data.dubbing.SupertonicText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrCSupertonicQualityTest {
    @Test fun egyptianHintsAndAbbreviationsImproveSpeechText() {
        val out = SupertonicText.arabicForSpeech("Dr. أحمد عايز يروح دلوقتي عشان مفيش وقت، OK")
        assertTrue(out.contains("دكتور"))
        assertTrue(out.contains("عَايِز"))
        assertTrue(out.contains("دِلْوَقْتِي"))
        assertTrue(out.contains("عَشَان"))
        assertTrue(out.contains("مَفِيش"))
        assertTrue(out.contains("أوكي"))
    }

    @Test fun deterministicSeedAndAdaptiveSteps() {
        val s1 = SupertonicEngine.seedFor("M1", "<ar>أهلاً</ar>")
        val s2 = SupertonicEngine.seedFor("M1", "<ar>أهلاً</ar>")
        val s3 = SupertonicEngine.seedFor("F1", "<ar>أهلاً</ar>")
        assertEquals(s1, s2)
        assertNotEquals(s1, s3)
        assertEquals(6, SupertonicEngine.adaptiveSteps(0.8, 8))
        assertEquals(8, SupertonicEngine.adaptiveSteps(2.2, 8))
        assertEquals(10, SupertonicEngine.adaptiveSteps(4.5, 8))
    }

    @Test fun splitFailedUnpacksOnlyFailingPhraseAndKeepsOthersMerged() {
        val l1 = DubLine(1, 0L, DUB_SAMPLE_RATE * 1L, "part one")
        val l2 = DubLine(2, DUB_SAMPLE_RATE * 1L, DUB_SAMPLE_RATE * 2L, "part two")
        val l3 = DubLine(3, DUB_SAMPLE_RATE * 5L, DUB_SAMPLE_RATE * 6L, "second A")
        val l4 = DubLine(4, DUB_SAMPLE_RATE * 6L, DUB_SAMPLE_RATE * 7L, "second B")
        val orig = DubPlan(listOf(l1, l2, l3, l4), DUB_SAMPLE_RATE * 8L)
        val mergedPlan = DubPlan(
            listOf(
                DubLine(1, l1.start, l2.end, "part one part two"),
                DubLine(3, l3.start, l4.end, "second A second B")
            ),
            orig.frames
        )
        val phrasing = LocalNeuralPhrasing(mergedPlan, mapOf(1 to listOf(1, 2), 3 to listOf(3, 4)))
        val split = phrasing.splitFailed(setOf(1), orig)
        assertEquals(3, split.plan.lines.size)
        assertEquals(listOf(1), split.originals(1))
        assertEquals(listOf(2), split.originals(2))
        assertEquals(listOf(3, 4), split.originals(3))
    }
}
