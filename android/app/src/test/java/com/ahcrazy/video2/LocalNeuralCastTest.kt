package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.*
import org.junit.Assert.*
import org.junit.Test

class LocalNeuralCastTest {
    private fun build(registers: List<GeminiRegister>): LocalNeuralCast {
        val speakers = registers.indices.map { it + 1 }
        val matches = speakers.associateWith { GeminiMatch(it, uncertain = it == speakers.last()) }
        val votes = speakers.associateWith { listOf(registers[it - 1]) }
        val direction = directGeminiCast(GeminiAttribution(matches, speakers), votes, emptyMap())
        return LocalNeuralCast.fromDirection(direction, LocalCastOrigin.DEVICE)
    }

    @Test fun castsDifferentStockVoicesByRegisterAndKeepsUnknownUncertain() {
        val cast = build(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE,
            GeminiRegister.MASCULINE, GeminiRegister.FEMININE, GeminiRegister.UNKNOWN))
        assertEquals(listOf("M1", "F1", "M2", "F2", "M3"), cast.speakers.map { it.voiceId })
        assertEquals(GeminiRegister.UNKNOWN, cast.speakers.last().register)
        assertEquals(setOf(5), cast.uncertain)
        assertEquals("F1", cast.voiceFor(2))
        assertEquals("M2", cast.voiceFor(3))
    }

    @Test fun moreThanFiveSpeakersInOneRegisterReuseStockVoicesWithoutMergingSpeakers() {
        val cast = build(List(7) { GeminiRegister.MASCULINE })
        assertEquals(7, cast.speakers.size)
        assertEquals(7, cast.matches.values.toSet().size)
        assertEquals(5, cast.speakers.map { it.voiceId }.toSet().size)
        assertTrue(cast.speakers.all { it.voiceId.startsWith("M") })
    }

    @Test fun userVoiceOverrideAffectsOnlyThatSpeakerAndSurvivesOtherChanges() {
        val cast = build(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE))
        val changed = cast.withVoice(2, "F4")
        assertEquals("M1", changed.voiceFor(1))
        assertEquals("F4", changed.voiceFor(2))
        assertTrue(changed.speakers.last().overridden)
        assertEquals("F1", cast.voiceFor(2))
        assertEquals(cast.matches, changed.matches)
        assertEquals(changed, changed.withVoice(2, "unknown"))
        assertEquals(changed, changed.withVoice(99, "M1"))
    }

    @Test fun conversationPreviewPrefersAnExchangeAndIndividualPreviewUsesOnlyThatSpeaker() {
        val cast = build(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE))
            .copy(matches = mapOf(1 to 1, 2 to 1, 3 to 2, 4 to 1))
        fun cue(n: Int, start: Long) = DubLine(n, start * DUB_SAMPLE_RATE, (start + 2) * DUB_SAMPLE_RATE, "cue $n")
        val plan = DubPlan(listOf(cue(1, 0), cue(2, 30), cue(3, 33), cue(4, 36)), 60L * DUB_SAMPLE_RATE)
        val sample = cast.preview(plan)
        assertTrue(sample.lines.size >= 2)
        assertEquals(2, sample.lines.map { cast.matches[it.number] }.distinct().size)
        assertEquals(0L, sample.lines.first().start)
        assertEquals(listOf(3), cast.preview(plan, 2).lines.map { it.number })
        assertTrue(cast.covers(plan))
        assertFalse(cast.covers(plan.copy(lines = plan.lines + cue(9, 50))))
    }
}
