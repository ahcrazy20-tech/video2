package com.ahcrazy.video2

import android.content.ContextWrapper
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.CarCallers
import com.ahcrazy.video2.data.LibraryStore
import com.ahcrazy.video2.data.dubbing.DubBackground
import com.ahcrazy.video2.data.dubbing.DubLeftovers
import com.ahcrazy.video2.data.dubbing.DubResume
import com.ahcrazy.video2.data.dubbing.DubRunState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** Deleting a video must take its saved dub with it; cleaning tools must wait for a working dub; strangers cannot browse the library. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DubLeftoversTest {
    private val key = "0123456789abcdef"

    private fun file(dir: File, name: String) = File(dir, name).apply { parentFile?.mkdirs(); writeText("x") }

    @Test fun deletingAVideoRemovesItsSavedDubAndNothingElse() {
        val files = Files.createTempDirectory("kadr-files").toFile(); val cache = Files.createTempDirectory("kadr-cache").toFile()
        try {
            val id = "abc"
            val mine = listOf(file(files, "dub-script/$id-$key.json"), file(files, "dub-fit/$id-$key.json"), file(files, "dub-fit/m-$id-$key.json"),
                file(files, "dub-direction/$id-$key.json"), file(files, "dub-fast/$id.json"), file(cache, "dub-hls/$id/part.ts"), file(files, "local-neural-casts/$id.json"))
            // another video, including one whose id starts with this one's
            val others = listOf(file(files, "dub-script/abc-def-$key.json"), file(files, "dub-fit/other-$key.json"), file(files, "dub-fast/abc-def.json"),
                file(cache, "dub-hls/abc-def/part.ts"), file(files, "local-neural-casts/abc-def.json"))
            val saved = DubResume.forVideo(files, id).also { it.recordState(DubRunState.RUNNING) }
            val savedOther = DubResume.forVideo(files, "abc-def").also { it.recordState(DubRunState.RUNNING) }
            assertEquals(DubRunState.RUNNING, saved.readProgress()?.state)

            DubLeftovers.clear(files, cache, id)

            mine.forEach { assertFalse(it.path, it.exists()) }
            others.forEach { assertTrue(it.path, it.exists()) }
            assertNull(DubResume.forVideo(files, id).readProgress())
            assertEquals(DubRunState.RUNNING, savedOther.readProgress()?.state)
        } finally { files.deleteRecursively(); cache.deleteRecursively() }
    }

    @Test fun theLibraryDeleteCallsIt() {
        val dir = Files.createTempDirectory("kadr-library-test").toFile()
        try {
            val ctx = object : ContextWrapper(RuntimeEnvironment.getApplication()) { override fun getFilesDir(): File = dir }
            val store = LibraryStore(ctx)
            val media = File(store.videosDir, "a.mp4").apply { writeText("x") }
            val video = SavedVideo(id = "vid-1", title = "t", localPath = media.path, sourceUrl = "", kind = MediaKind.OTHER)
            store.add(video)
            val saved = file(dir, "dub-script/vid-1-$key.json")
            DubResume.forVideo(dir, "vid-1").recordState(DubRunState.RUNNING)
            store.delete(video)
            assertFalse(saved.exists())
            assertNull(DubResume.forVideo(dir, "vid-1").readProgress())
        } finally { dir.deleteRecursively() }
    }

    @Test fun aHeadlessDubCountsAsBusy() = kotlinx.coroutines.runBlocking {
        assertFalse(DubBackground.busy())
        DubBackground.headless("owned") {
            assertTrue(DubBackground.busy())
            assertTrue(DubBackground.isRunning("owned"))
            assertTrue("owned" in DubBackground.running.value)
            try {
                DubBackground.headless("owned") { fail("duplicate owner entered") }
                fail("duplicate owner was accepted")
            } catch (_: com.ahcrazy.video2.data.dubbing.DubAlreadyRunning) { }
        }
        assertFalse(DubBackground.busy())
        assertFalse(DubBackground.isRunning("owned"))
    }

    @Test fun onlyTheCarTheAssistantAndThisAppAreKnownCallers() {
        val own = "com.ahcrazy.video2"
        assertTrue(CarCallers.allowed(own, own))
        assertTrue(CarCallers.allowed("com.google.android.projection.gearhead", own))
        assertTrue(CarCallers.allowed("com.google.android.googlequicksearchbox", own))
        assertTrue(CarCallers.allowed("com.android.bluetooth", own))
        assertFalse(CarCallers.allowed("com.example.snoop", own))
        assertFalse(CarCallers.allowed("com.google.android.projection.gearhead.fake", own))
        assertFalse(CarCallers.allowed("", own))
    }
}
