package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.core.dubbing.DubFit
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.data.TranslationManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Shortens only the dubbed lines that cannot be spoken in their slot even with a gentle speed-up. The subtitles stay as they
 * are: this changes the text that is spoken. Results are saved per source file, so a retry or a resumed run speaks the same words.
 * Without a saved language-model key, or when the models fail, the plan is returned unchanged and the old speed-up logic applies.
 */
internal object DubShorten {
    private const val BATCH = 25

    suspend fun apply(context: Context, translations: TranslationManager, videoId: String, source: DubSource, plan: DubPlan,
                      cacheOnly: Boolean = false): DubPlan =
        withContext(Dispatchers.IO) {
            val candidates = DubFit.candidates(plan)
            if (candidates.isEmpty()) return@withContext plan
            val ctx = currentCoroutineContext()
            val language = SubLang.entries.firstOrNull { it.code == source.language }?.englishName?.takeIf { source.language != "auto" } ?: "the same language as the line"
            val file = cacheFile(context, videoId, source, plan)
            val saved = readCache(file)
            val changes = linkedMapOf<Int, String>()
            val todo = mutableListOf<DubFit.Candidate>()
            for (c in candidates) saved[c.index]?.takeIf { c.text == it.first }?.let { changes[c.index] = it.second } ?: todo.add(c)
            if (cacheOnly) return@withContext DubFit.apply(plan, changes)
            // Saved after every batch (a timeout or stop keeps the finished ones), and a line the model answered for but left as
            // it was is saved as it was: asking again could shorten it differently, which is a new voice take for a spoken line.
            val known = LinkedHashMap<Int, String>(changes)
            var failed = 0
            for (batch in todo.chunked(BATCH)) {
                ctx.ensureActive()
                val reply = try { translations.askAnyChat(DubFit.system(language), DubFit.user(batch)) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                if (reply == null) { if (++failed >= 2) break else continue }
                DubFit.accept(batch, reply).forEachIndexed { i, text -> if (text != null) changes[batch[i].index] = text }
                batch.forEach { known[it.index] = changes[it.index] ?: it.text }
                writeCache(file, candidates, known)
            }
            DubFit.apply(plan, changes)
        }

    private fun cacheFile(context: Context, videoId: String, source: DubSource, plan: DubPlan): File {
        val key = MessageDigest.getInstance("SHA-256").digest(
            "${source.file.absolutePath}|${source.length}|${source.modified}|${plan.lines.size}".toByteArray()
        ).joinToString("") { "%02x".format(it) }.take(16)
        return File(File(context.filesDir, "dub-fit").apply { mkdirs() }, "${videoId.filter { it.isLetterOrDigit() || it == '-' }}-$key.json")
    }

    private fun readCache(file: File): Map<Int, Pair<String, String>> = runCatching {
        val o = JSONObject(file.readText())
        o.keys().asSequence().associate { k -> k.toInt() to o.getJSONObject(k).let { it.getString("from") to it.getString("to") } }
    }.getOrDefault(emptyMap())

    private fun writeCache(file: File, candidates: List<DubFit.Candidate>, changes: Map<Int, String>) = runCatching {
        val o = JSONObject()
        candidates.forEach { c -> changes[c.index]?.let { o.put(c.index.toString(), JSONObject().put("from", c.text).put("to", it)) } }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
