package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.*
import com.ahcrazy.video2.ui.browser.*
import com.ahcrazy.video2.data.reusableSegment
import org.junit.Assert.*
import org.junit.Test

class BrowserPerformanceTest {
    private fun clip(i: Int) = DetectedMedia("https://example.org/$i.mp4", "clip", MediaKind.MP4)

    @Test fun checkNewSourcesBeforeRetryingAndRespectWaits() {
        val sources = listOf(clip(1).copy(probed = true, checkedAtMs = 100L),
            clip(2).copy(probed = true, probeProblem = MediaProblem.NETWORK),
            clip(3).copy(probeRetryAtMs = 300L), clip(4).copy(drm = DRMKind.WIDEVINE),
            clip(5).copy(probeProblem = MediaProblem.EXPIRED), clip(6))
        assertEquals(listOf(6, 2, 1).map { clip(it).url }, verificationQueue(sources, 200L))
        assertEquals(6, verificationQueue((1..12).map(::clip)).size)
    }

    @Test fun rankingPreservesTiesAndSignals() {
        val clips = listOf(clip(1), clip(2).copy(height = 1080), clip(3), clip(4).copy(fromAd = true))
        assertEquals(clips.sortedByDescending(::mediaScore), rankSources(clips))
    }

    @Test fun incompleteCachedRangesAreNotReused() {
        assertFalse(reusableSegment(0L, null))
        assertFalse(reusableSegment(9L, 10L))
        assertFalse(reusableSegment(11L, 10L))
        assertTrue(reusableSegment(10L, 10L))
        assertTrue(reusableSegment(12L, null))
    }
}
