package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.core.dubbing.DubLine
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Saved acting directions of one video, keyed by its line numbers and wording so an edited script asks again. */
internal object DubDirectorStore {
    fun file(context: Context, videoId: String, lines: List<DubLine>): File {
        val md = MessageDigest.getInstance("SHA-256")
        lines.forEach { md.update("${it.number}|${it.start}|${it.text}\n".toByteArray()) }
        val key = md.digest().joinToString("") { "%02x".format(it) }.take(16)
        return File(File(context.filesDir, "dub-direction").apply { mkdirs() }, "${videoId.filter { it.isLetterOrDigit() || it == '-' }}-$key.json")
    }

    fun read(file: File): Map<Int, String> = runCatching {
        val o = JSONObject(file.readText())
        o.keys().asSequence().associate { it.toInt() to o.getString(it) }
    }.getOrDefault(emptyMap())

    fun write(file: File, notes: Map<Int, String>) {
        runCatching {
            val o = JSONObject()
            notes.forEach { (k, v) -> o.put(k.toString(), v) }
            val tmp = File(file.path + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}
