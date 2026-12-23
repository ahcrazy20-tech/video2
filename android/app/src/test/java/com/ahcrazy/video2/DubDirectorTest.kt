package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubDirector
import com.ahcrazy.video2.core.dubbing.DubLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DubDirectorTest {
    private fun line(n: Int, startSec: Double, endSec: Double, text: String = "line $n") =
        DubLine(n, (startSec * DUB_SAMPLE_RATE).toLong(), (endSec * DUB_SAMPLE_RATE).toLong(), text)

    private val lines = listOf(line(1, 0.0, 2.0), line(2, 2.5, 4.0), line(3, 4.5, 6.0), line(4, 12.0, 13.0), line(5, 13.5, 15.0))
    private val speaker = mapOf(1 to 0, 2 to 0, 3 to 1, 4 to 1, 5 to 1)

    @Test fun beatsFollowSpeakerChangesAndLongPauses() {
        val beats = DubDirector.beats(lines, { speaker.getValue(it.number) }, { "male" }, { true })
        assertEquals(listOf(listOf(1, 2), listOf(3), listOf(4, 5)), beats.map { it.lines })
        assertEquals("line 1 / line 2", beats[0].text)
    }

    @Test fun unspokenLinesSplitBeats() {
        val beats = DubDirector.beats(lines, { 0 }, { "x" }, { it.number != 2 })
        assertEquals(listOf(listOf(1), listOf(3), listOf(4, 5)), beats.map { it.lines })
    }

    @Test fun parsesNumberedDirectionsAndDropsJunk() {
        val beats = DubDirector.beats(lines, { speaker.getValue(it.number) }, { "male" }, { true })
        val reply = """
            1: tense, low voice, barely holding back anger
            2: -
            3) warm and relaxed, smiling.
            7: out of range
            1: duplicate is ignored
        """.trimIndent()
        val got = DubDirector.parse(reply, beats)
        assertEquals(mapOf(0 to "tense, low voice, barely holding back anger", 2 to "warm and relaxed, smiling"), got)
        assertEquals(mapOf(1 to "a b c", 2 to "a b c"), DubDirector.lineNotes(beats.subList(0, 1), mapOf(0 to "a b c")))
    }

    @Test fun cleanRejectsTagsAndOverlongText() {
        assertNull(DubDirector.clean(""))
        assertEquals("loud shout", DubDirector.clean("\"<loud> shout|\""))
        assertNull(DubDirector.clean("x".repeat(101)))
        assertNull(DubDirector.clean("123 456"))
        assertTrue(DubDirector.parse(null, emptyList()).isEmpty())
    }
}
