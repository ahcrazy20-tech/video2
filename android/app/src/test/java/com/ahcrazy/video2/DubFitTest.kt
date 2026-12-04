package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubFit
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import org.junit.Assert.*
import org.junit.Test

class DubFitTest {
    private fun plan(vararg lines: Triple<Double, Double, String>) = DubPlan(
        lines.mapIndexed { i, (s, e, t) -> DubLine(i + 1, (s * DUB_SAMPLE_RATE).toLong(), (e * DUB_SAMPLE_RATE).toLong(), t) },
        (lines.last().second * DUB_SAMPLE_RATE).toLong())

    @Test fun onlyLinesThatCannotFitAreCandidates() {
        val p = plan(Triple(0.0, 2.0, "مرحبا بكم"), Triple(2.0, 3.0, "هذه جملة طويلة جدا جدا لا يمكن نطقها في ثانية واحدة أبدا مهما أسرعنا"))
        val c = DubFit.candidates(p)
        assertEquals(listOf(1), c.map { it.index })
        assertTrue(c[0].maxChars in 8..30)
    }

    @Test fun scriptDecidesSpeakingRate() {
        assertTrue(DubFit.charsPerSecond("hello there") > DubFit.charsPerSecond("مرحبا بكم"))
        assertTrue(DubFit.charsPerSecond("你好世界你好") < DubFit.charsPerSecond("مرحبا بكم"))
    }

    @Test fun acceptsOnlyRealShorterRewrites() {
        val batch = listOf(DubFit.Candidate(0, "a very long original line", 10), DubFit.Candidate(1, "another long original line", 10),
            DubFit.Candidate(2, "third long original line here", 10))
        val out = DubFit.accept(batch, "1. short one\n2. this reply is far too long to be a fix\n3. [max 10] brief")
        assertEquals("short one", out[0]) // 9 chars
        assertNull(out[1])
        assertEquals("brief", out[2])
        assertEquals(listOf<String?>(null, null, null), DubFit.accept(batch, "garbage"))
        assertEquals(listOf<String?>(null, null, null), DubFit.accept(batch, null))
    }

    @Test fun applyChangesOnlyNamedLines() {
        val p = plan(Triple(0.0, 1.0, "one"), Triple(1.0, 2.0, "two"))
        assertEquals(listOf("one", "2"), DubFit.apply(p, mapOf(1 to "2")).lines.map { it.text })
        assertSame(p, DubFit.apply(p, emptyMap()))
    }
}
