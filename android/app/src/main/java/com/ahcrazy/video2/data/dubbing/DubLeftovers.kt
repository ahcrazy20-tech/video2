package com.ahcrazy.video2.data.dubbing

import java.io.File

/**
 * What a dub keeps for one video OUTSIDE the library's own folders: the saved voices and speaker notes (checkpoint), the saved
 * wording of the script and shortening passes, the lines the render had to rush, the acting notes and the joined HLS audio.
 * Deleting a video used to leave all of it behind (hundreds of MB of voice takes per dubbed video, until the 30-day prune).
 */
internal object DubLeftovers {
    /** The id part used in these file names (letters, digits and dashes, as every writer of these files makes it). */
    private fun safe(videoId: String) = videoId.filter { it.isLetterOrDigit() || it == '-' }

    /** Names of the wording / notes files of [videoId]: `<id>-<16 hex>.json` (and `m-<id>-...` for the measured shortening round). */
    internal fun isKeyedFile(name: String, videoId: String): Boolean {
        val id = Regex.escape(safe(videoId))
        return Regex("^(m-)?$id-[0-9a-f]{16}\\.json(\\.tmp)?$").matches(name)
    }

    fun clear(filesDir: File, cacheDir: File, videoId: String) {
        if (safe(videoId).isEmpty()) return
        runCatching { DubResume.forVideo(filesDir, videoId).clear() }
        runCatching { DubResume.forVideo(cacheDir, videoId).clear() } // a checkpoint left in the old cache location
        for (folder in listOf("dub-script", "dub-fit", "dub-direction")) {
            File(filesDir, folder).listFiles()?.filter { isKeyedFile(it.name, videoId) }?.forEach { runCatching { it.delete() } }
        }
        File(File(filesDir, "dub-fast"), "${safe(videoId)}.json").let { runCatching { it.delete() } }
        runCatching { File(cacheDir, "dub-hls/$videoId").deleteRecursively() }
        runCatching { LocalNeuralCasting.clear(filesDir, videoId) }
        runCatching { LocalDubTakes.clear(cacheDir, videoId) }
        runCatching { com.ahcrazy.video2.data.narration.NarrationStore.delete(filesDir, videoId) } // the narrator track («مسلسل مسموع»)
    }
}
