package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.data.dubbing.DubResume
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DubSharedTakesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val wav = ByteArray(200) { it.toByte() }

    @Test fun shortLineSavedInOneEpisodeIsReusedInTheNext() {
        val shared = tmp.newFolder("shared")
        val one = DubResume(tmp.newFolder("ep1"), shared = shared)
        val take = GeminiTake("Kore", "تمام", "", "ar-EG")
        one.save(take, wav)
        val two = DubResume(tmp.newFolder("ep2"), shared = shared)
        assertTrue(two.has(take))
        assertArrayEquals(wav, two.takeOrNull(take))
    }

    @Test fun otherVoiceOrLongLineIsNotShared() {
        val shared = tmp.newFolder("shared")
        val one = DubResume(tmp.newFolder("ep1"), shared = shared)
        val long = GeminiTake("Kore", "كلمة ".repeat(20), "", "ar-EG")
        one.save(long, wav)
        one.save(GeminiTake("Kore", "تمام", "", "ar-EG"), wav)
        val two = DubResume(tmp.newFolder("ep2"), shared = shared)
        assertFalse(two.has(long))
        assertFalse(two.has(GeminiTake("Puck", "تمام", "", "ar-EG")))
    }
}
