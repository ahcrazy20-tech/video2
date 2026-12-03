package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.core.util.TrackEdit
import java.io.File

/** Reading, editing, deleting and binding the subtitle tracks saved with a video (the files live in its subtitle folder). */
internal object SubtitleTrackStore {
    fun cues(video: SavedVideo, key: String): List<SubCue> =
        video.subtitleTracks[key]?.let(::File)?.takeIf { it.isFile }?.let { SrtCodec.parse(it) }.orEmpty()

    private fun dir(library: LibraryStore, video: SavedVideo) = File(File(library.subtitlesDir, video.id), "tracks").apply { mkdirs() }

    /** Saves edited lines of an existing track (sorted, blanks dropped). Returns false if the track is unknown or empty. */
    fun save(library: LibraryStore, video: SavedVideo, key: String, cues: List<SubCue>): Boolean {
        val path = video.subtitleTracks[key] ?: return false
        val clean = TrackEdit.normalized(cues)
        if (clean.isEmpty()) return false
        File(path).writeText(SrtCodec.write(clean, "original"))
        return true
    }

    /** Adds a new track (for example a translation) under a key that is not taken yet, and returns its key. */
    fun add(library: LibraryStore, video: SavedVideo, wantedKey: String, cues: List<SubCue>): String? {
        val clean = TrackEdit.normalized(cues)
        if (clean.isEmpty()) return null
        val fresh = library.byId(video.id) ?: video
        var key = wantedKey
        var n = 2
        while (key in fresh.subtitleTracks) key = "$wantedKey-${n++}"
        val file = File(dir(library, fresh), "$key.srt")
        file.writeText(SrtCodec.write(clean, "original"))
        library.setSubtitleTracks(fresh.id, fresh.subtitleTracks + (key to file.absolutePath), fresh.subtitleFiles, fresh.subtitleTargetLang)
        return key
    }

    /** Dubbing reads "target" (the translation) first, else "orig". Binds [key] as one of them. */
    fun bind(library: LibraryStore, video: SavedVideo, key: String, asTarget: Boolean): Boolean {
        val fresh = library.byId(video.id) ?: return false
        val path = fresh.subtitleTracks[key] ?: return false
        val files = fresh.subtitleFiles + ((if (asTarget) "target" else "orig") to path)
        val lang = if (asTarget) key.substringBefore('-').takeIf { it.length in 2..3 } else fresh.subtitleTargetLang
        return library.setSubtitleTracks(fresh.id, fresh.subtitleTracks, files, lang)
    }

    /** Removes the track and its file; any dubbing binding that pointed at it is dropped. */
    fun delete(library: LibraryStore, video: SavedVideo, key: String): Boolean {
        val fresh = library.byId(video.id) ?: return false
        val path = fresh.subtitleTracks[key] ?: return false
        File(path).delete()
        val files = fresh.subtitleFiles.filterValues { it != path }
        val target = if ("target" in files) fresh.subtitleTargetLang else null
        return library.setSubtitleTracks(fresh.id, fresh.subtitleTracks - key, files, target)
    }

    fun isBound(video: SavedVideo, key: String): Pair<Boolean, Boolean> {
        val path = video.subtitleTracks[key] ?: return false to false
        return (video.subtitleFiles["orig"] == path) to (video.subtitleFiles["target"] == path)
    }
}
