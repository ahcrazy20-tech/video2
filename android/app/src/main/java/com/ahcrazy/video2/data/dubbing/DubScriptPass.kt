package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.DubScript
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.data.DiagLog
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
 * Runs before the voices: [adapt] rewrites the translation as a dubbing script, [check] compares each spoken line with the
 * source line and repairs the ones whose meaning drifted. Only text requests (Groq and other free models first), never voice quota.
 * Results are saved per source file so a resumed or repeated dub speaks the same words. Any failure leaves the plan unchanged.
 */
internal object DubScriptPass {
    private const val ADAPT_BATCH = 40
    private const val CHECK_BATCH = 50

    suspend fun apply(context: Context, translations: TranslationManager, videoId: String, source: DubSource, plan: DubPlan,
                      originalTrack: File?, adapt: Boolean, check: Boolean, cacheOnly: Boolean = false): DubPlan = withContext(Dispatchers.IO) {
        if (!adapt && !check) return@withContext plan
        val ctx = currentCoroutineContext()
        val language = SubLang.entries.firstOrNull { it.code == source.language }?.englishName?.takeIf { source.language != "auto" && source.language != null }
            ?: "the same language as the line"
        val hint = if (source.language == "ar") ", spoken Egyptian colloquial Arabic" else ""
        val refs = DubScript.matchReferences(plan, readTrack(originalTrack, source.file))
        val items = DubScript.items(plan, refs)
        if (items.isEmpty()) return@withContext plan
        val file = cacheFile(context, videoId, source, plan, adapt, check)
        val saved = readCache(file)
        val changes = linkedMapOf<Int, String>()
        val todo = ArrayList<DubScript.Item>()
        for (item in items) saved[item.index]?.takeIf { s -> s.first == item.text }?.let { s -> changes[item.index] = s.second } ?: todo.add(item)
        DiagLog.log("dub", "script pass: video ${videoId.take(8)}, ${items.size} lines, ${items.size - todo.size} wording already saved, ${todo.size} to ask${if (cacheOnly) " (offline)" else ""}")
        // Offline: only the wording saved by earlier runs is applied (so lines already spoken keep matching); nothing is asked online.
        if (cacheOnly) return@withContext DubScript.apply(plan, changes)
        var completed = false
        try {
            val adapted = linkedMapOf<Int, String>()
            if (adapt) for (batch in todo.chunked(ADAPT_BATCH)) {
                ctx.ensureActive()
                val reply = ask(translations, DubScript.adaptSystem(language, hint), DubScript.adaptUser(batch))
                DubScript.acceptAdapted(batch, reply).forEachIndexed { i, t -> if (t != null) adapted[batch[i].index] = t }
            }
            if (check) {
                val judged = todo.filter { it.reference != null }
                val bad = ArrayList<DubScript.Item>()
                for (batch in judged.chunked(CHECK_BATCH)) {
                    ctx.ensureActive()
                    val pairs = batch.map { it.reference!! to (adapted[it.index] ?: it.text) }
                    val reply = ask(translations, DubScript.judgeSystem(language), DubScript.judgeUser(pairs))
                    DubScript.parseVerdicts(reply, batch.size).forEachIndexed { i, b -> if (b) bad.add(batch[i]) }
                }
                for (batch in bad.chunked(CHECK_BATCH)) {
                    ctx.ensureActive()
                    val req = batch.map { Triple(it.reference!!, adapted[it.index] ?: it.text, it.maxChars) }
                    val reply = ask(translations, DubScript.repairSystem(language, hint), DubScript.repairUser(req))
                    val fixed = DubScript.acceptRepair(req, reply)
                    batch.forEachIndexed { i, item ->
                        // A line that stays bad goes back to the plain translation, which is safer than a drifted rewrite.
                        fixed[i]?.let { adapted[item.index] = it } ?: adapted.remove(item.index)
                    }
                }
                DiagLog.log("dub", "meaning check: ${judged.size} lines, ${bad.size} repaired")
            }
            changes.putAll(adapted)
            completed = true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagLog.log("dub", "script pass failed", e) }
        // A line the model left as it was is remembered too: asking again on a resume could give a different rewrite, and a
        // changed word is a new voice take (a line already spoken would be spoken again and spend quota).
        val toSave = if (completed) changes + todo.filter { it.index !in changes }.associate { it.index to it.text } else changes
        if (toSave.isNotEmpty()) writeCache(file, items, toSave)
        DubScript.apply(plan, changes)
    }

    private suspend fun ask(t: TranslationManager, system: String, user: String): String? =
        try { t.askAnyChat(system, user) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private fun readTrack(orig: File?, spokenFile: File): List<Triple<Double, Double, String>> {
        if (orig == null || !orig.isFile || orig.absolutePath == spokenFile.absolutePath || orig.length() > 8L * 1024 * 1024) return emptyList()
        return runCatching { SrtCodec.parse(orig).map { Triple(it.startSec, it.endSec, it.original) } }.getOrDefault(emptyList())
    }

    private fun cacheFile(context: Context, videoId: String, source: DubSource, plan: DubPlan, adapt: Boolean, check: Boolean): File {
        val key = MessageDigest.getInstance("SHA-256").digest(
            "${source.file.absolutePath}|${source.length}|${source.modified}|${plan.lines.size}|$adapt|$check".toByteArray()
        ).joinToString("") { "%02x".format(it) }.take(16)
        return File(File(context.filesDir, "dub-script").apply { mkdirs() }, "${videoId.filter { it.isLetterOrDigit() || it == '-' }}-$key.json")
    }

    private fun readCache(file: File): Map<Int, Pair<String, String>> = runCatching {
        val o = JSONObject(file.readText())
        o.keys().asSequence().associate { k -> k.toInt() to o.getJSONObject(k).let { it.getString("from") to it.getString("to") } }
    }.getOrDefault(emptyMap())

    private fun writeCache(file: File, items: List<DubScript.Item>, changes: Map<Int, String>) = runCatching {
        val o = JSONObject()
        items.forEach { c -> changes[c.index]?.let { o.put(c.index.toString(), JSONObject().put("from", c.text).put("to", it)) } }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
