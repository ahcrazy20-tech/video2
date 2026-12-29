package com.ahcrazy.video2

import android.content.ContextWrapper
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.LibraryStore
import com.ahcrazy.video2.ui.library.libraryResumeCandidate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryStoreTest {
    @Test fun oldLibraryKeepsPathsCaptionsAndResumeDataAfterSaving() {
        withFiles { ctx ->
            val legacy = File(ctx.filesDir, "library.json")
            legacy.writeText("""{"videos":[{"id":"kept","title":"ملف","sourceUrl":"https://example.org/a.mp4","localPath":"/original/a.mp4","kind":"MP4","durationSec":100,"lastPositionSec":20,"subtitleFiles":{"target":"/original/subs.srt"},"dubbedAudioPath":"/original/dub.m4a"}]}""")
            val library = LibraryStore(ctx)
            val original = requireNotNull(library.byId("kept"))
            assertEquals(0L, original.lastPlayedAt)
            assertEquals(20.0, original.lastPositionSec, 0.0)
            library.updatePosition(original, 25.0, null)
            val restored = requireNotNull(LibraryStore(ctx).byId("kept"))
            assertTrue(restored.lastPlayedAt > 0L)
            assertEquals(original.localPath, restored.localPath)
            assertEquals(original.subtitleFiles, restored.subtitleFiles)
            assertEquals(original.dubbedAudioPath, restored.dubbedAudioPath)
            assertEquals(25.0, restored.lastPositionSec, 0.0)
            assertTrue(JSONObject(legacy.readText()).has("videos"))
        }
    }

    @Test fun aPositionSavedSoonIsVisibleAtOnceAndWrittenOnFlush() {
        withFiles { ctx ->
            val library = LibraryStore(ctx)
            val video = SavedVideo(id = "v", title = "V", sourceUrl = "", localPath = "/v.mp4", durationSec = 100.0)
            library.add(video)
            library.savePositionSoon(video, 33.0, null)
            // The player and the library screen see it at once, without a write on the calling thread.
            assertEquals(33.0, requireNotNull(library.byId("v")).lastPositionSec, 0.0)
            library.flush()
            val restored = requireNotNull(LibraryStore(ctx).byId("v"))
            assertEquals(33.0, restored.lastPositionSec, 0.0)
            assertEquals(100.0, requireNotNull(restored.durationSec), 0.0)
            assertTrue(restored.lastPlayedAt > 0L)
        }
    }

    @Test fun aPositionForAnUnknownVideoIsIgnored() {
        withFiles { ctx ->
            val library = LibraryStore(ctx)
            library.savePositionSoon(SavedVideo(id = "gone", title = "Gone", sourceUrl = "", localPath = "/gone.mp4"), 5.0, 10.0)
            library.flush()
            assertNull(LibraryStore(ctx).byId("gone"))
        }
    }

    @Test fun deletingAnImportedPlaylistCannotDeleteTheWholeVideoDirectory() {
        withFiles { ctx ->
            val store = LibraryStore(ctx)
            val other = File(store.videosDir, "kept.mp4").apply { writeText("fixture") }
            val playlist = File(store.videosDir, "imported.m3u8").apply { writeText("#EXTM3U\n") }
            val video = SavedVideo(id = "imported", title = "Imported playlist", localPath = playlist.path,
                sourceUrl = "", kind = MediaKind.HLS)
            store.add(video)
            store.delete(video)
            assertTrue(other.isFile)
            assertFalse(playlist.exists())
            assertNull(LibraryStore(ctx).byId(video.id))
        }
    }

    @Test fun resumeUsesRecentUnfinishedPlaybackWithALegacyFallback() {
        val old = SavedVideo(id = "old", title = "Old", sourceUrl = "", localPath = "/old.mp4", createdAt = 5L,
            durationSec = 100.0, lastPositionSec = 24.0)
        val recent = old.copy(id = "recent", lastPlayedAt = 30L)
        val finished = old.copy(id = "finished", lastPositionSec = 99.0, lastPlayedAt = 60L)
        assertEquals(old, libraryResumeCandidate(listOf(finished, old)))
        assertEquals(recent, libraryResumeCandidate(listOf(old, finished, recent)))
        assertNull(libraryResumeCandidate(listOf(finished, recent.copy(lastPositionSec = 2.0))))
    }

    @Test fun damagedRowsDoNotHideOtherVideosOrFolders() = withFiles { ctx ->
        val raw = """{"videos":[null,{"id":"ok","title":"A","sourceUrl":"","localPath":"/a.mp4"},{}],"folders":[{},{"id":"f","name":"F"}]}"""
        File(ctx.filesDir, "library.json").writeText(raw)
        val library = LibraryStore(ctx)
        assertEquals("f", library.folders.value.single().id)
        library.rename(library.videos.value.single(), "B")
        assertEquals("B", LibraryStore(ctx).byId("ok")?.title)
        assertEquals(raw, ctx.filesDir.listFiles()!!.single { it.name.startsWith("library-recovery-") }.readText())
    }

    private fun withFiles(block: (ContextWrapper) -> Unit) {
        val dir = Files.createTempDirectory("kadr-library-test").toFile()
        try {
            block(object : ContextWrapper(RuntimeEnvironment.getApplication()) {
                override fun getFilesDir(): File = dir
            })
        } finally { dir.deleteRecursively() }
    }
}
