package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.DiagText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DiagTextTest {
    @Test fun keysAndTokensNeverSurviveIntoALogLine() {
        val raw = "failed https://x.test/v1?key=AIzaSyA1234567890abcdefghijklmnopqrstu and gsk_abcdefgh12345678 Authorization: Bearer abcdef1234567890abcdef"
        val clean = DiagText.scrub(raw)
        assertFalse(clean.contains("AIzaSyA1234567890"))
        assertFalse(clean.contains("gsk_abcdefgh"))
        assertFalse(clean.contains("abcdef1234567890abcdef"))
        assertTrue(clean.contains("failed"))
    }

    @Test fun aLineIsOneLineWithATimestampAndTagAndIsCapped() {
        val line = DiagText.line(0L, "dub", "first\nsecond\r\nthird " + "x".repeat(2_000), maxChars = 50)
        assertEquals(1, line.lines().size)
        assertTrue(line.startsWith("1970-01-01 00:00:00 dub first second"))
        assertTrue(line.endsWith("…"))
    }

    @Test fun aFailureIsDescribedByItsClassCauseAndWhereItHappened() {
        val text = DiagText.describe(IllegalStateException("outer", IOException("socket closed")))
        assertTrue(text.startsWith("IllegalStateException: outer <- IOException: socket closed @ "))
        assertTrue(text.contains("DiagTextTest"))
    }

    @Test fun tailKeepsTheNewestNonBlankLines() {
        assertEquals("c\nd", DiagText.tail("a\n\nb\nc\nd\n", 2))
    }
}
