package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.FrameTally
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTallyTest {
    @Test fun countsSlowAndStutteringFramesPerScreen() {
        val tally = FrameTally()
        repeat(170) { tally.add("library", 8.0) }
        repeat(28) { tally.add("library", 20.0) }
        repeat(2) { tally.add("library", 60.0) }
        repeat(150) { tally.add("player", 5.0) }
        val lines = tally.report()
        assertEquals(2, lines.size)
        // 30 of 200 frames are over 16.7 ms (the 20 ms ones and the 60 ms ones), 2 are over 33.4 ms, the worst took 60 ms.
        assertEquals("library: 200 frames, 30 over 16 ms (15.0%), 2 over 33 ms, worst 60 ms", lines[0])
        assertEquals("player: 150 frames, 0 over 16 ms (0.0%), 0 over 33 ms, worst 5 ms", lines[1])
    }

    @Test fun aScreenWithFewFramesKeepsCountingUntilItHasEnough() {
        val tally = FrameTally()
        repeat(50) { tally.add("settings", 10.0) }
        assertTrue(tally.report().isEmpty())
        repeat(80) { tally.add("settings", 10.0) }
        assertEquals(listOf("settings: 130 frames, 0 over 16 ms (0.0%), 0 over 33 ms, worst 10 ms"), tally.report())
        // A report starts the count again.
        assertTrue(tally.report().isEmpty())
    }

    @Test fun flushWritesEverythingEvenWithFewFrames() {
        val tally = FrameTally()
        repeat(3) { tally.add("browser", 40.0) }
        assertEquals(listOf("browser: 3 frames, 3 over 16 ms (100.0%), 3 over 33 ms, worst 40 ms"), tally.flush())
        assertTrue(tally.flush().isEmpty())
    }

    @Test fun theWorstFrameNamesWhereItsTimeWent() {
        val tally = FrameTally()
        var asked = 0
        repeat(150) { tally.add("library", 8.0) { asked++; "never" } } // fast frames never ask
        tally.add("library", 40.0) { asked++; "layout 3, draw 30" }
        tally.add("library", 25.0) { asked++; "layout 20, draw 2" } // slow, but not the worst: not asked
        assertEquals(1, asked)
        assertEquals(listOf("library: 152 frames, 2 over 16 ms (1.3%), 1 over 33 ms, worst 40 ms (layout 3, draw 30)"), tally.report())
    }

    @Test fun aSlowerFrameReplacesThePhasesOfTheOldWorst() {
        val tally = FrameTally()
        tally.add("player", 30.0) { "draw 25" }
        tally.add("player", 90.0) { "layout 80" }
        assertEquals(listOf("player: 2 frames, 2 over 16 ms (100.0%), 1 over 33 ms, worst 90 ms (layout 80)"), tally.flush())
    }

    @Test fun framesThatMissedTheirMomentAreCountedApartFromLongOnes() {
        val tally = FrameTally()
        // A still screen: the display runs slower, a frame of 18 ms is on time.
        repeat(120) { tally.add("translate", 18.0, late = false) }
        repeat(3) { tally.add("translate", 30.0, late = true) }
        assertEquals(listOf("translate: 123 frames, 3 late, 123 over 16 ms (100.0%), 0 over 33 ms, worst 30 ms"), tally.report())
    }
}
