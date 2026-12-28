package com.ahcrazy.video2.data.narration

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Where the narrator track of a video lives: one wav the length of the video (silent except where the narrator speaks) and a small notes file. */
internal object NarrationStore {
    private fun safe(videoId: String) = videoId.filter { it.isLetterOrDigit() || it == '-' }
    private fun dir(context: Context) = File(context.filesDir, "narration").also { it.mkdirs() }

    fun wav(context: Context, videoId: String) = File(dir(context), "${safe(videoId)}.wav")
    fun notes(context: Context, videoId: String) = File(dir(context), "${safe(videoId)}.json")

    /** True when a narrator track was built and has at least one spoken line. */
    fun isReady(context: Context, videoId: String): Boolean =
        wav(context, videoId).length() > 1024 && lineCount(context, videoId) > 0

    fun lineCount(context: Context, videoId: String): Int =
        runCatching { JSONObject(notes(context, videoId).readText()).optJSONArray("lines")?.length() ?: 0 }.getOrDefault(0)

    fun delete(filesDir: File, videoId: String) {
        val id = safe(videoId)
        if (id.isEmpty()) return
        val folder = File(filesDir, "narration")
        runCatching { File(folder, "$id.wav").delete() }
        runCatching { File(folder, "$id.json").delete() }
        runCatching { File(folder, "$id.wav.tmp").delete() }
    }
}
