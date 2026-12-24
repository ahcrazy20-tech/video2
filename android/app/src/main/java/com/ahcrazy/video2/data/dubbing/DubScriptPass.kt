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
    private val RETRY_REASONS = setOf("too long", "tags", "line break", "too short")

    suspend fun apply(context: Context, translations: TranslationManager, videoId: String, source: DubSource, plan: DubPlan,
                      originalTrack: File?, adapt: Boolean, check: Boolean, cacheOnly: Boolean = false,
                      background: String = ""): DubPlan = withContext(Dispatchers.IO) {
        if (!adapt && !check) return@withContext plan
        val ctx = currentCoroutineContext()
        val language = SubLang.entries.firstOrNull { it.code == source.language }?.englishName?.takeIf { source.language != "auto" && source.language != null }
            ?: "the same language as the line"
        // The rewrite keeps the dialect the viewer chose for the translation (Gulf); otherwise spoken Egyptian, as before.
        val hint = if (source.language == "ar") (if (translations.arabicStyleFor(videoId) == "gulf") ", spoken Gulf (Saudi) colloquial Arabic" else ", spoken Egyptian colloquial Arabic") else ""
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
        // Batch by batch (rewrite, meaning check, repair) with the cache written after each one: a timeout or a stop keeps every
        // finished batch, so the next try only asks for the rest (before, one stop lost the whole pass and every resume paid it again).
        // A line the model left as it was is saved too: asking again could give a different rewrite, and a changed word is a new
        // voice take (a line already spoken would be spoken again and spend quota).
        val known = LinkedHashMap<Int, String>(changes)
        val reasons = linkedMapOf<String, Int>()
        var judgedTotal = 0; var badTotal = 0; var failedBatches = 0
        try {
            for (batch in todo.chunked(ADAPT_BATCH)) {
                ctx.ensureActive()
                val adapted = linkedMapOf<Int, String>()
                var answered = true
                if (adapt) {
                    val reply = ask(translations, DubScript.adaptSystem(language, hint, background), DubScript.adaptUser(batch))
                    if (reply == null) answered = false
                    val judged = DubScript.judgeAdapted(batch, reply)
                    judged.forEachIndexed { i, (text, _) -> if (text != null) adapted[batch[i].index] = text }
                    // A rewrite refused for its size, its tags or a line break is asked once more with the reason; nothing else is retried.
                    val again = batch.indices.filter { judged[it].second?.reason in RETRY_REASONS }
                    if (again.isNotEmpty() && reply != null) {
                        val items = again.map { batch[it] }
                        val reply2 = ask(translations, DubScript.adaptSystem(language, hint, background), DubScript.retryUser(items, again.map { judged[it].second!! }))
                        DubScript.judgeAdapted(items, reply2).forEachIndexed { k, (text, why) ->
                            if (text != null) { adapted[items[k].index] = text; reasons.merge("fixed on retry", 1, Int::plus) }
                            else reasons.merge("still ${why?.reason}", 1, Int::plus)
                        }
                    }
                    judged.forEach { (text, why) -> if (text != null) reasons.merge("rewritten", 1, Int::plus) else if (why != null && why.reason !in RETRY_REASONS) reasons.merge(why.reason, 1, Int::plus) else if (why != null) reasons.merge("first try ${why.reason}", 1, Int::plus) }
                }
                if (check) {
                    val judged = batch.filter { it.reference != null }
                    val bad = ArrayList<DubScript.Item>()
                    for (part in judged.chunked(CHECK_BATCH)) {
                        ctx.ensureActive()
                        val pairs = part.map { it.reference!! to (adapted[it.index] ?: it.text) }
                        val reply = ask(translations, DubScript.judgeSystem(language), DubScript.judgeUser(pairs))
                        if (reply == null) answered = false
                        DubScript.parseVerdicts(reply, part.size).forEachIndexed { i, b -> if (b) bad.add(part[i]) }
                    }
                    for (part in bad.chunked(CHECK_BATCH)) {
                        ctx.ensureActive()
                        val req = part.map { Triple(it.reference!!, adapted[it.index] ?: it.text, it.maxChars) }
                        val reply = ask(translations, DubScript.repairSystem(language, hint, background), DubScript.repairUser(req))
                        val fixed = DubScript.acceptRepair(req, reply)
                        part.forEachIndexed { i, item ->
                            // A line that stays bad goes back to the plain translation, which is safer than a drifted rewrite.
                            fixed[i]?.let { adapted[item.index] = it } ?: adapted.remove(item.index)
                        }
                    }
                    judgedTotal += judged.size; badTotal += bad.size
                }
                // A batch nobody answered is not saved as "unchanged": it stays to be asked next time.
                if (!answered) { if (++failedBatches >= 2) break else continue }
                changes.putAll(adapted)
                batch.forEach { known[it.index] = adapted[it.index] ?: it.text }
                writeCache(file, items, known)
            }
            if (adapt && reasons.isNotEmpty()) DiagLog.log("dub", "script pass: rewrite results ${reasons.entries.joinToString(", ") { "${it.key} ${it.value}" }}")
            if (check) DiagLog.log("dub", "meaning check: $judgedTotal lines, $badTotal repaired")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagLog.log("dub", "script pass failed", e) }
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
