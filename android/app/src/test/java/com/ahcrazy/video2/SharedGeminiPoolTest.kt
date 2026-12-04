package com.ahcrazy.video2

import android.content.Context
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.data.dubbing.GeminiTask
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SharedGeminiPoolTest {
    @Test fun everyStageSeesWhatAnotherStageParkedAndItIsSaved() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("pool-test", Context.MODE_PRIVATE)
        val slots = listOf(GeminiKeyPool.label("gemini", "key-one"), GeminiKeyPool.label("gemini2", "key-two"))
        val translation = GeminiKeyPool.forApp(prefs, slots)
        val dubbing = GeminiKeyPool.forApp(prefs, slots)
        val until = System.currentTimeMillis() + 600_000
        translation.parkLane(0, "gemini-2.5-flash", until)
        translation.park(1, GeminiTask.SPEECH, until)
        assertFalse(dubbing.isLaneAvailable(0, "gemini-2.5-flash"))
        assertTrue(dubbing.isLaneAvailable(1, "gemini-2.5-flash"))
        assertFalse(dubbing.isAvailable(1, GeminiTask.SPEECH))
        assertEquals(2, prefs.all.size)
    }

    @Test fun labelIsStableAndNeverContainsTheKey() {
        val a = GeminiKeyPool.label("gemini", "AIza-secret")
        assertEquals(a, GeminiKeyPool.label("gemini", "AIza-secret"))
        assertFalse(a.contains("secret"))
        assertNotEquals(a, GeminiKeyPool.label("gemini", "AIza-other"))
    }
}
