package com.ahcrazy.video2

import com.ahcrazy.video2.data.GeminiVision
import com.ahcrazy.video2.data.SceneBrief
import com.ahcrazy.video2.data.VideoFrame
import com.ahcrazy.video2.data.VideoFrames
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiVisionTest {
    @Test fun frameTimesCoverTheWholeVideo() {
        val t = VideoFrames.timesFor(100.0, 4)
        assertEquals(listOf(12.5, 37.5, 62.5, 87.5), t)
        assertTrue(VideoFrames.timesFor(0.0, 4).isEmpty())
    }

    @Test fun requestCarriesPromptAndEveryFrameWithItsTime() {
        val frames = listOf(VideoFrame(65.0, byteArrayOf(1, 2, 3)), VideoFrame(3700.0, byteArrayOf(4)))
        val json = GeminiVision.requestJson("describe", frames)
        val parts = json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(5, parts.length())
        assertEquals("describe", parts.getJSONObject(0).getString("text"))
        assertEquals("Frame at 01:05:", parts.getJSONObject(1).getString("text"))
        assertEquals("image/jpeg", parts.getJSONObject(2).getJSONObject("inlineData").getString("mimeType"))
        assertEquals("Frame at 1:01:40:", parts.getJSONObject(3).getString("text"))
        assertFalse(json.getJSONObject("generationConfig").has("responseSchema"))
    }

    @Test fun briefIsBoundedAndEmptyWhenUseless() {
        assertEquals("", SceneBrief.asNotes("ok"))
        assertTrue(SceneBrief.asNotes("A kitchen. Two people talk casually. ".repeat(100)).length < 1_700)
        assertTrue(SceneBrief.prompt("T", listOf(VideoFrame(5.0, ByteArray(0)))).contains("00:05"))
    }
}
