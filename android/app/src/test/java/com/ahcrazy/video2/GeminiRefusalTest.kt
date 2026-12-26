package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.GeminiRefusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google's content filter: which endings are a refusal, and what the job card says about it. */
class GeminiRefusalTest {
    @Test fun theFilterIsRecognisedInBothEndpointsWords() {
        assertEquals("PROHIBITED_CONTENT", GeminiRefusal.code("content_filter: PROHIBITED_CONTENT"))
        assertEquals("content_filter", GeminiRefusal.code("content_filter"))
        assertEquals("SAFETY", GeminiRefusal.code("SAFETY"))
        assertEquals("OTHER", GeminiRefusal.native("", "OTHER"))
        assertEquals("PROHIBITED_CONTENT", GeminiRefusal.native("PROHIBITED_CONTENT", ""))
    }

    @Test fun otherEndingsAreNotARefusal() {
        listOf("stop", "STOP", "length", "MAX_TOKENS", "RECITATION", "", null).forEach { assertNull(it, GeminiRefusal.code(it)) }
        assertNull(GeminiRefusal.native("STOP", null))
    }

    @Test fun theCardSaysHowManyLinesAndIsRecognisedForItsButtons() {
        val m = GeminiRefusal.pausedMessage(50, 640, "PROHIBITED_CONTENT")
        assertTrue(m, m.contains("50") && m.contains("640") && m.contains("PROHIBITED_CONTENT"))
        assertTrue("the Groq button looks for this word", m.contains("جمناي"))
        assertTrue(GeminiRefusal.isPaused(m))
        assertFalse(m.contains("المزودين التانيين"))
        assertTrue(GeminiRefusal.pausedMessage(50, 640, "SAFETY", "HTTP 429").contains("HTTP 429"))
        assertFalse(GeminiRefusal.isPaused("جمناي مش بيرد دلوقتي"))
        assertFalse(GeminiRefusal.isPaused(null))
    }
}
