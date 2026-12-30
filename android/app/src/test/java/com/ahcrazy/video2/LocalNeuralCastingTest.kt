package com.ahcrazy.video2

import android.content.ContextWrapper
import com.ahcrazy.video2.core.dubbing.*
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.dubbing.DubSource
import com.ahcrazy.video2.data.dubbing.GeminiDubMedia
import com.ahcrazy.video2.data.dubbing.LocalNeuralCasting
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
class LocalNeuralCastingTest {
    @Test fun persistsManualCastingAndRejectsAChangedSource() {
        val dir = Files.createTempDirectory("local-cast-test").toFile()
        try {
            val ctx = object : ContextWrapper(RuntimeEnvironment.getApplication()) { override fun getFilesDir(): File = dir }
            val videoFile = File(dir, "clip.mp4").apply { writeText("video") }
            val srt = File(dir, "captions.srt").apply { writeText("captions") }
            val line = DubLine(1, 0, DUB_SAMPLE_RATE.toLong(), "Hello")
            val plan = DubPlan(listOf(line), 2L * DUB_SAMPLE_RATE)
            val source = DubSource(plan, "en", true, srt, srt.length(), srt.lastModified())
            val video = SavedVideo(id = "local-1", title = "clip", localPath = videoFile.path, sourceUrl = "", kind = MediaKind.OTHER)
            val media = GeminiDubMedia.from(video, source)
            val cast = LocalNeuralCast(listOf(LocalNeuralSpeaker(1, GeminiRegister.FEMININE, "F3", true)),
                mapOf(1 to 1), emptySet(), LocalCastOrigin.DEVICE)
            LocalNeuralCasting.save(ctx, video.id, source, media, cast)
            assertEquals(cast, LocalNeuralCasting.load(ctx, video.id, source, media))
            assertEquals(cast, LocalNeuralCasting.decode(LocalNeuralCasting.encode(cast)))
            srt.writeText("new captions with a different length")
            val changed = source.copy(length = srt.length(), modified = srt.lastModified())
            assertNull(LocalNeuralCasting.load(ctx, video.id, changed, media))
            LocalNeuralCasting.clear(dir, video.id)
            assertNull(LocalNeuralCasting.load(ctx, video.id, source, media))
        } finally { dir.deleteRecursively() }
    }
}
