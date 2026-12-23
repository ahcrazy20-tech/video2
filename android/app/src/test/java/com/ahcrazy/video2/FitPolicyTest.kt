package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.FitPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class FitPolicyTest {
    private val sr = DUB_SAMPLE_RATE
    private fun frames(sec: Double) = (sec * sr).toInt()

    @Test fun aLineThatFitsComfortablyDoesNotStartEarly() {
        // 2.4 s of speech in a 2 s room needs 1.2x: fine
        assertEquals(0, FitPolicy.preRoll(frames(2.4), frames(2.0), frames(1.0).toLong()))
    }

    @Test fun aHurriedLineTakesWhatIsMissingAtTheComfortableSpeed() {
        // 3.6 s in a 2 s room: at 1.35x it needs 2.67 s, 0.67 s missing, but at most 0.35 s may be taken
        assertEquals(frames(0.35), FitPolicy.preRoll(frames(3.6), frames(2.0), frames(1.0).toLong()))
        // 2.97 s in 2 s: 2.2 s at 1.35x, 0.2 s missing
        assertEquals(frames(2.97 / 1.35 - 2.0).toDouble(), FitPolicy.preRoll(frames(2.97), frames(2.0), frames(1.0).toLong()).toDouble(), 2.0)
    }

    @Test fun nothingIsTakenFromSilenceThatIsNotFree() {
        assertEquals(0, FitPolicy.preRoll(frames(3.6), frames(2.0), 0L))
        assertEquals(frames(0.1), FitPolicy.preRoll(frames(3.6), frames(2.0), frames(0.1).toLong()))
    }

    @Test fun freeSilenceKeepsAGuardAfterThePreviousLine() {
        assertEquals(0L, FitPolicy.freeBefore(lineStart = 10_000L, reservedEnd = 9_000L))
        assertEquals(0L, FitPolicy.freeBefore(lineStart = 10_000L, reservedEnd = 50_000L))
        val guard = (FitPolicy.GUARD_SEC * sr).toLong()
        assertEquals(sr.toLong() - guard, FitPolicy.freeBefore(lineStart = 10L * sr, reservedEnd = 9L * sr))
    }
}
