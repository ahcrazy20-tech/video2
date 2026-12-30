package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.*
import org.junit.Assert.*
import org.junit.Test

class LocalNeuralPhrasingTest {
    private fun line(n: Int, start: Double, end: Double, text: String) =
        DubLine(n, (start * DUB_SAMPLE_RATE).toLong(), (end * DUB_SAMPLE_RATE).toLong(), text)
    private val plan = DubPlan(listOf(line(1, 0.0, 1.0, "They know"),
        line(2, 1.05, 2.2, "they can."), line(3, 2.3, 3.3, "Another"),
        line(4, 3.4, 4.4, "speaker"), line(5, 4.9, 5.9, "after a gap")), 6L * DUB_SAMPLE_RATE)
    private val cast = LocalNeuralCast(listOf(
        LocalNeuralSpeaker(1, GeminiRegister.FEMININE, "F1"),
        LocalNeuralSpeaker(2, GeminiRegister.MASCULINE, "M1")),
        mapOf(1 to 1, 2 to 1, 3 to 1, 4 to 2, 5 to 2), emptySet(), LocalCastOrigin.DEVICE)

    @Test fun joinsOnlyConfidentContinuousFragmentsAndKeepsOriginalLineMapping() {
        val phrased = LocalNeuralPhrasing.build(plan, cast)
        assertEquals(listOf("They know they can.", "Another", "speaker", "after a gap"), phrased.plan.lines.map { it.text })
        assertEquals(listOf(1, 2), phrased.originals(1))
        assertEquals(plan.lines[1].end, phrased.plan.lines[0].end)
        assertEquals(plan.frames, phrased.plan.frames)
        assertEquals(5, plan.lines.size)
    }

    @Test fun noSpeakerEvidenceOrUncertainAttributionKeepsTheOriginal() {
        assertEquals(plan, LocalNeuralPhrasing.build(plan, null).plan)
        assertEquals(plan, LocalNeuralPhrasing.build(plan, cast.copy(uncertain = setOf(2))).plan)
    }
}
