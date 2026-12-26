package com.ahcrazy.video2

import com.ahcrazy.video2.core.media.DesktopSite
import com.ahcrazy.video2.core.media.FindInPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserViewModeTest {
    private val pixel = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AP2A.240805.005; wv) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.39 Mobile Safari/537.36"

    @Test fun phoneUserAgentBecomesTheDesktopOneWithTheSameChromeVersion() {
        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.39 Safari/537.36",
            DesktopSite.userAgent(pixel)
        )
    }

    @Test fun noPhoneMarkerSurvivesInTheDesktopUserAgent() {
        val desktop = DesktopSite.userAgent(pixel)
        assertFalse(desktop.contains("Android"))
        assertFalse(desktop.contains("Mobile"))
        assertFalse(desktop.contains("; wv"))
        assertFalse(desktop.contains("Version/4.0"))
    }

    @Test fun anUnknownOrMissingUserAgentFallsBackToAFixedDesktopOne() {
        assertEquals(DesktopSite.FALLBACK_USER_AGENT, DesktopSite.userAgent(null))
        assertEquals(DesktopSite.FALLBACK_USER_AGENT, DesktopSite.userAgent(""))
        assertEquals(DesktopSite.FALLBACK_USER_AGENT, DesktopSite.userAgent("Dalvik/2.1.0 (Linux; U; Android 14)"))
        assertTrue(DesktopSite.FALLBACK_USER_AGENT.contains("X11; Linux x86_64"))
    }

    @Test fun theViewportScriptReplacesTheTagBeforeThePageSettles() {
        val js = DesktopSite.VIEWPORT_SCRIPT
        assertTrue(js.contains("width=1024"))
        assertTrue(js.contains("MutationObserver"))
        // Runs once per page and stops watching, so a heavy page is not scanned for ever.
        assertTrue(js.contains("__v2Desktop"))
        assertTrue(js.contains("disconnect"))
    }

    @Test fun findLabelCountsFromOneAndHandlesNoMatches() {
        assertEquals("", FindInPage.label(0, 0, "", true))
        assertEquals("", FindInPage.label(0, 0, "   ", false))
        assertEquals("مفيش نتايج", FindInPage.label(0, 0, "abc", true))
        assertEquals("No matches", FindInPage.label(0, 0, "abc", false))
        assertEquals("1 / 14", FindInPage.label(0, 14, "abc", true))
        assertEquals("14 / 14", FindInPage.label(13, 14, "abc", true))
        // A stale position from the previous search never shows a number past the total.
        assertEquals("3 / 3", FindInPage.label(9, 3, "abc", true))
    }

    @Test fun findQueryIsCappedAndBlankIsNotSearched() {
        assertEquals(FindInPage.MAX_QUERY, FindInPage.clean("x".repeat(500)).length)
        assertEquals("hello", FindInPage.clean("hello"))
        assertFalse(FindInPage.shouldSearch("  "))
        assertTrue(FindInPage.shouldSearch(" a "))
    }
}
