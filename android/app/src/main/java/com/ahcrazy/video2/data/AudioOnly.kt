package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import java.io.File
import java.util.UUID

/** «صوت فقط»: saves the sound of a library video as its own m4a file in the library. */
internal object AudioOnly {
    fun save(library: LibraryStore, video: SavedVideo, titleSuffix: String): SavedVideo {
        val source = File(video.localPath)
        if (!source.exists()) throw IllegalStateException("ملف الفيديو مش موجود")
        val id = UUID.randomUUID().toString()
        val work = File(library.videosDir, "$id.audio-work")
        val dest = File(library.videosDir, "$id.m4a")
        try {
            val part = AudioExtractor.extractWhole(source, work) {}
            if (!part.file.renameTo(dest)) { part.file.copyTo(dest, overwrite = true) }
            if (dest.length() <= 0) throw IllegalStateException("ما قدرناش نحفظ الصوت")
            val saved = SavedVideo(id = id, title = video.title + titleSuffix, sourceUrl = video.sourceUrl, pageUrl = video.pageUrl,
                localPath = dest.absolutePath, kind = MediaKind.M4A, durationSec = video.durationSec, fileSize = dest.length(),
                extractionMethod = "audio-only", folderId = video.folderId)
            library.add(saved)
            return saved
        } catch (e: Exception) {
            dest.delete()
            throw e
        } finally {
            work.deleteRecursively()
        }
    }
}
