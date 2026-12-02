package com.ahcrazy.video2

import com.ahcrazy.video2.data.GeminiTranscriber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeminiTranscriberTest {
    @Test fun timesAcceptClockAndPlainSeconds() {
        assertEquals(83.0, GeminiTranscriber.parseTime("01:23")!!, 0.001)
        assertEquals(3723.5, GeminiTranscriber.parseTime("1:02:03.5")!!, 0.001)
        assertEquals(12.0, GeminiTranscriber.parseTime(12)!!, 0.001)
        assertNull(GeminiTranscriber.parseTime("soon"))
    }

    @Test fun cuesAreOrderedClampedAndKeepSoundTags() {
        val reply = """```json
            [{"start":"00:05","end":"00:09","text":"[laughs]"},{"start":"00:00","end":"00:04","text":"أهلا"},
             {"start":"00:58","end":"01:30","text":"♪ la la"},{"start":"00:10","end":"00:10","text":""}]
            ```"""
        val cues = GeminiTranscriber.parseCues(reply, 60.0)
        assertEquals(listOf("أهلا", "[laughs]", "♪ la la"), cues.map { it.original })
        assertEquals(60.0, cues.last().endSec, 0.001)
        assertEquals(listOf(0, 1, 2), cues.map { it.index })
    }
}
