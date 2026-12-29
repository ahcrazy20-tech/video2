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
