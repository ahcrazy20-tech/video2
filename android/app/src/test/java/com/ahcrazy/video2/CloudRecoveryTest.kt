package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.TranslationParts
import com.ahcrazy.video2.data.KeepAlive
import com.ahcrazy.video2.ui.player.SpeechIndex
import com.ahcrazy.video2.ui.player.isDubSpeaking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudRecoveryTest {
    @Test fun restartMergesIndependentPartsAndHonorsReviewedLines() {
        val dir = java.nio.file.Files.createTempDirectory("parts").toFile()
        try {
            val snapshot = File(dir, "ar.json")
            val rows = (1..4).map { SubCue(it, it.toDouble(), it + 0.5, "source $it") }
            val parts = TranslationParts(snapshot)
            parts.save(listOf(rows[1].copy(translated = "ب"), rows[2]))
            parts.save(listOf(rows[0].copy(translated = "أ"), rows[3].copy(original = "changed", translated = "د")))
            assertFalse(snapshot.exists())
            File(dir, "ar.json.parts/broken.json").writeText("[")
            val done = mutableMapOf(1 to rows[0].copy(translated = "reviewed"))
            TranslationParts(snapshot).restore(rows, done)
            assertEquals(setOf(1, 2), done.keys)
            assertEquals("reviewed", done[1]?.translated)
            assertEquals("ب", done[2]?.translated)
            parts.clear()
            assertFalse(File(dir, "ar.json.parts").exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun overlapAndEndBoundariesMatchOriginalPlayback() {
        val spans = listOf(50L..90L, 10L..60L, 17L..22L, 100L..115L, 115L..125L, 140L..140L)
        val index = SpeechIndex(spans)
        for (ms in -1L..145L) assertEquals(isDubSpeaking(spans, ms), ms in index)
    }

    @Test fun lastReleaseNotifiesRunningServiceOnce() {
        val app = RuntimeEnvironment.getApplication()
        var calls = 0
        KeepAlive.acquire(app, "test", "test")
        KeepAlive.refreshService = { calls++ }
        try {
            KeepAlive.release(app, "test")
            KeepAlive.release(app, "test")
            shadowOf(app.mainLooper).idle()
            assertEquals(1, calls)
            assertFalse(KeepAlive.active.containsKey("test"))
        } finally { KeepAlive.refreshService = null }
    }
}
