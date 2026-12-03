package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.GeminiReaction
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.core.dubbing.StoredCue
import com.ahcrazy.video2.core.dubbing.storedDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoredAnalysisTest {
    private fun line(n: Int, startSec: Double) = DubLine(n, (startSec * DUB_SAMPLE_RATE).toLong(), ((startSec + 1) * DUB_SAMPLE_RATE).toLong(), "line $n")
    private val plan = DubPlan((1..4).map { line(it, it * 2.0) }, 12L * DUB_SAMPLE_RATE)

    @Test fun savedNotesBecomeADirectionWithoutAudio() {
        val cues = listOf(
            StoredCue(2.0, 3.0, "p0:Speaker_1", GeminiRegister.MASCULINE, GeminiTone.NATURAL, null),
            StoredCue(4.0, 5.0, "p0:Speaker_2", GeminiRegister.FEMININE, GeminiTone.HAPPY, GeminiReaction.LAUGH),
            StoredCue(6.0, 7.0, "p0:Speaker_1", GeminiRegister.MASCULINE, GeminiTone.SAD, null),
            StoredCue(8.0, 9.0, "p0:Speaker_2", GeminiRegister.FEMININE, GeminiTone.NATURAL, null))
        assertNotNull(storedDirection(plan, cues))
        val direction = storedDirection(plan, cues)!!
        assertEquals(2, direction.cast.size)
        assertEquals(direction.voiceFor(1), direction.voiceFor(3))
        assertTrue(direction.voiceFor(1) != direction.voiceFor(2))
        assertEquals(GeminiRegister.MASCULINE, direction.cast.first { it.id == 1 }.register)
        assertEquals(GeminiRegister.FEMININE, direction.cast.first { it.id == 2 }.register)
        assertEquals(GeminiReaction.LAUGH, direction.performance.getValue(2).reaction)
    }

    @Test fun thinCoverageFallsBackToListening() {
        val cues = listOf(StoredCue(2.0, 3.0, "p0:Speaker_1", GeminiRegister.MASCULINE, GeminiTone.NATURAL, null))
        assertNull(storedDirection(plan, cues))
        assertNull(storedDirection(plan, emptyList()))
    }

    @Test fun textGuessedNotesNeverTriggerReactions() {
        val cues = (1..4).map { StoredCue(it * 2.0, it * 2.0 + 1, "t:1", GeminiRegister.UNKNOWN, GeminiTone.NATURAL, GeminiReaction.SIGH, fromText = true) }
        val direction = storedDirection(plan, cues)!!
        assertEquals(null, direction.performance.getValue(1).reaction)
        assertTrue(direction.matches.getValue(1).estimated)
    }
}
