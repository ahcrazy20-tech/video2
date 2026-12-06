package com.ahcrazy.video2

import com.ahcrazy.video2.data.cast.LocalFileServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastRangeTest {
    @Test fun explicitRange() = assertEquals(100L to 199L, LocalFileServer.parseRange("bytes=100-199", 1000))

    @Test fun openEndedRangeRunsToTheEnd() = assertEquals(900L to 999L, LocalFileServer.parseRange("bytes=900-", 1000))

    @Test fun suffixRangeCountsFromTheEnd() = assertEquals(500L to 999L, LocalFileServer.parseRange("bytes=-500", 1000))

    @Test fun endBeyondTheFileIsCut() = assertEquals(0L to 999L, LocalFileServer.parseRange("bytes=0-5000", 1000))

    @Test fun badRangesAreRejected() {
        assertNull(LocalFileServer.parseRange("bytes=2000-3000", 1000))
        assertNull(LocalFileServer.parseRange("bytes=50-10", 1000))
        assertNull(LocalFileServer.parseRange(null, 1000))
        assertNull(LocalFileServer.parseRange("items=1-2", 1000))
    }
}
