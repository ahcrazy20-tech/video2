package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.StartReport
import org.junit.Assert.assertEquals
import org.junit.Test

class StartReportTest {
    @Test fun aColdStartIsCountedFromTheProcess() {
        assertEquals("cold start (build 540): application +20 ms, application ready +40 ms, activity starting +60 ms, first frame +97 ms",
            StartReport.line("540", listOf("application" to 20L, "application ready" to 40L, StartReport.OPENING to 60L, "first frame" to 97L)))
    }

    @Test fun openingAnAppWhoseProcessRanForANightJobIsCountedFromTheOpening() {
        // The numbers of a real report: the process had been started by a background job more than three hours earlier.
        assertEquals("opened, the process was already running for 206 min (build 536): activity created +40 ms, first frame +52 ms",
            StartReport.line("536", listOf("application" to 30L, "application ready" to 55L, StartReport.OPENING to 12_389_312L,
                "activity created" to 12_389_352L, "first frame" to 12_389_364L)))
    }

    @Test fun aReportWithoutTheOpeningMarkKeepsTheOldForm() {
        assertEquals("cold start (build x): application +20 ms, first frame +9000 ms",
            StartReport.line("x", listOf("application" to 20L, "first frame" to 9_000L)))
    }
}
