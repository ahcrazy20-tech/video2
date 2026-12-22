package com.ahcrazy.video2.data.backup

import android.content.Context
import com.ahcrazy.video2.core.dubbing.Pronunciation
import org.json.JSONObject
import java.io.File

/**
 * What the app has learned from the user (glossary, pronunciation list, series names/terms and voices, learned subtitle
 * edits, speaker names, skip points, review cards) as one small JSON file, to move to a new phone. No API keys, no videos.
 */
internal object KnowledgeBackup {
    private const val FORMAT = "kadr-knowledge"
    const val MAX_BYTES = 8 * 1024 * 1024
    private val files = listOf("series-voices.json", "flashcards.json", "Translations/learned-edits.txt")
    private const val SERIES_DIR = "Translations/series/"
    /** Preference file to the keys taken from it (null = every key). */
    private val prefs = mapOf("dub-pron" to null, "speaker-names" to null, "series-skip" to null,
        "translate-choices" to setOf("glossary"))

    /** Only known files may be written by a restore: no other path, no climbing out of the folder. */
    fun allowedPath(path: String): Boolean = path in files ||
        (path.startsWith(SERIES_DIR) && path.removePrefix(SERIES_DIR).let { it.isNotBlank() && '/' !in it && '\\' !in it && it != ".." && it != "." })

    fun export(context: Context): ByteArray {
        val root = context.filesDir
        val outFiles = JSONObject()
        val series = File(root, SERIES_DIR).listFiles().orEmpty().filter { it.isFile }.map { SERIES_DIR + it.name }
        (files + series).forEach { path -> File(root, path).takeIf { it.isFile }?.let { outFiles.put(path, it.readText()) } }
        val outPrefs = JSONObject()
        prefs.forEach { (name, keys) ->
            val values = JSONObject()
            context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
                if (v is String && (keys == null || k in keys)) values.put(k, v)
            }
            if (values.length() > 0) outPrefs.put(name, values)
        }
        return JSONObject().put("format", FORMAT).put("version", 1).put("files", outFiles).put("prefs", outPrefs)
            .toString().toByteArray()
    }

    /** Writes the backup back and returns how many files and lists were restored. Throws on a file that isn't ours. */
    fun restore(context: Context, bytes: ByteArray): Int {
        require(bytes.size <= MAX_BYTES) { "too large" }
        val json = JSONObject(String(bytes))
        require(json.optString("format") == FORMAT && json.optInt("version") == 1) { "not a Kadr knowledge backup" }
        var count = 0
        json.optJSONObject("files")?.let { saved ->
            saved.keys().forEach { path ->
                if (!allowedPath(path)) return@forEach
                val target = File(context.filesDir, path).apply { parentFile?.mkdirs() }
                target.writeText(saved.getString(path))
                count++
            }
        }
        json.optJSONObject("prefs")?.let { saved ->
            prefs.forEach { (name, keys) ->
                val values = saved.optJSONObject(name) ?: return@forEach
                val edit = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                values.keys().forEach { k -> if (keys == null || k in keys) edit.putString(k, values.getString(k)) }
                edit.apply()
                count++
            }
        }
        Pronunciation.load(context.getSharedPreferences("dub-pron", Context.MODE_PRIVATE).getString("text", "").orEmpty())
        return count
    }
}
