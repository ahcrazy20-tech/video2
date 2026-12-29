package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.offline.CueJson
import java.io.File

/** Immutable, atomic batches. A completed snapshot always wins after an interrupted cleanup. */
internal class TranslationParts(snapshot: File) {
    private val dir = File(snapshot.parentFile, snapshot.name + ".parts")

    fun save(batch: List<SubCue>) {
        val translated = batch.filter { it.translated.isNotBlank() }
        if (translated.isEmpty()) return
        dir.mkdirs()
        CueJson.write(File(dir, java.util.UUID.randomUUID().toString() + ".json"), translated)
    }

    fun restore(source: List<SubCue>, done: MutableMap<Int, SubCue>) {
        val files = dir.listFiles() ?: return
        val originals = source.associateBy { it.index }
        for (file in files) {
            if (file.extension != "json") continue
            val rows = try { CueJson.read(file) } catch (_: org.json.JSONException) { continue }
                catch (_: java.io.FileNotFoundException) { continue }
            for (row in rows) {
                val original = originals[row.index] ?: continue
                if (original.original == row.original && original.startSec == row.startSec &&
                    original.endSec == row.endSec && row.translated.isNotBlank() && row.index !in done)
                    done[row.index] = row
            }
        }
    }

    fun clear() { dir.deleteRecursively() }
}

/** A restarted review must not apply edits to different source lines or a new translation. */
internal fun restoredReview(file: File, input: List<SubCue>): List<SubCue>? {
    if (!file.isFile || input.isEmpty()) return null
    val rows = runCatching { CueJson.read(file) }.getOrNull() ?: return null
    if (rows.size != input.size * 2 || rows.take(input.size) != input) return null
    val result = rows.drop(input.size)
    if (result.indices.any { result[it].copy(translated = input[it].translated) != input[it] }) return null
    return result
}
