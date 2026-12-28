package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.DubScript
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.net.TextStage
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
    /** A batch that no provider could take for its size is asked again as two halves, down to this many lines. */
    private const val HALVE_MIN = 12
    /** Batches asked at the same time once one of them was answered (the free providers' limits are per minute, not per request). */
    private const val PARALLEL_BATCHES = 3
    private val RETRY_REASONS = setOf("too long", "tags", "line break", "too short", "negation")

    suspend fun apply(context: Context, translations: TranslationManager, videoId: String, source: DubSource, plan: DubPlan,
                      originalTrack: File?, adapt: Boolean, check: Boolean, cacheOnly: Boolean = false,
                      background: String = ""): DubPlan =
        applyWith(context, { system, user -> translations.askAnyChat(system, user) }, translations.arabicStyleFor(videoId) == "gulf",
            videoId, source, plan, originalTrack, adapt, check, cacheOnly, background,
            glossary = runCatching { com.ahcrazy.video2.core.util.Glossary.parse(translations.glossaryText).map { it.source to it.target } }.getOrDefault(emptyList()),
            // The meaning check is a judge: a model of another family than the one that wrote the line (when one has a key). The family
            // is read from this batch's own notes, because batches run side by side (see TranslationManager.AskNotes).
            judgeModel = { system, user ->
                translations.askAnyChat(system, user, TextStage.CHECK, avoidFamily = currentCoroutineContext()[TranslationManager.AskNotes]?.family)
            })

    /** The same pass with the model call and the dialect handed in, so it can run in a unit test without a phone or a key. */
    internal suspend fun applyWith(context: Context, askModel: suspend (String, String) -> String?, gulf: Boolean, videoId: String, source: DubSource,
                                   plan: DubPlan, originalTrack: File?, adapt: Boolean, check: Boolean, cacheOnly: Boolean = false,
                                   background: String = "", glossary: List<Pair<String, String>> = emptyList(),
                                   tooBig: () -> Boolean = { false },
                                   judgeModel: (suspend (String, String) -> String?)? = null): DubPlan = withContext(Dispatchers.IO) {
        if (!adapt && !check) return@withContext plan
        val ctx = currentCoroutineContext()
        val language = SubLang.entries.firstOrNull { it.code == source.language }?.englishName?.takeIf { source.language != "auto" && source.language != null }
            ?: "the same language as the line"
        // The rewrite keeps the dialect the viewer chose for the translation (Gulf); otherwise spoken Egyptian, as before.
        val hint = if (source.language == "ar") (if (gulf) ", spoken Gulf (Saudi) colloquial Arabic" else ", spoken Egyptian colloquial Arabic (words like مش، ده، دلوقتي، عشان، إزاي، كده، عايز; never لن، لم، سوف، ماذا، لماذا، الآن، يجب أن)") else ""
        val refs = DubScript.matchReferences(plan, readTrack(originalTrack, source.file))
        val items = DubScript.items(plan, refs)
        if (items.isEmpty()) return@withContext plan
        val (file, saved) = loadSaved(context, videoId, source, plan)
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
        var flaggedTotal = 0
        var judgedTotal = 0; var badTotal = 0; var failedBatches = 0; var unchecked = 0
        // Batches are asked a few at a time: this guards the counters above, the queue and the saved file.
        val state = Any()
        fun <R> sync(b: () -> R): R = synchronized(state) { b() }
        val clock = BatchClock("script pass", PARALLEL_BATCHES)
        try {
            val queue = ArrayDeque(todo.chunked(ADAPT_BATCH).map { it to false })
            // Until one batch has been answered only one is asked at a time: models that answer nothing cost two requests, not a round of them.
            var healthy = false
            suspend fun processBatch(batch: List<DubScript.Item>, isHalf: Boolean) {
                // This batch's own notes: which model family answered, whether a provider was skipped for size.
                withContext(TranslationManager.AskNotes()) {
                    val notes = currentCoroutineContext()[TranslationManager.AskNotes]
                    ctx.ensureActive()
                    val adapted = linkedMapOf<Int, String>()
                    // With the rewrite switched off the meaning check is the only thing a batch asks, and it must be answered to count.
                    var answered = !adapt
                    if (adapt) {
                        val reply = ask(askModel, DubScript.adaptSystem(language, hint, background), DubScript.adaptUser(batch))
                        answered = reply != null
                        val judged = DubScript.judgeAdapted(batch, reply)
                        judged.forEachIndexed { i, (text, _) -> if (text != null) adapted[batch[i].index] = text }
                        // A rewrite refused for its size, its tags or a line break is asked once more with the reason; nothing else is retried.
                        val again = batch.indices.filter { judged[it].second?.reason in RETRY_REASONS }
                        if (again.isNotEmpty() && reply != null) {
                            val items = again.map { batch[it] }
                            val reply2 = ask(askModel, DubScript.adaptSystem(language, hint, background), DubScript.retryUser(items, again.map { judged[it].second!! }))
                            DubScript.judgeAdapted(items, reply2).forEachIndexed { k, (text, why) ->
                                if (text != null) { adapted[items[k].index] = text; sync { reasons.merge("fixed on retry", 1, Int::plus) } }
                                else sync { reasons.merge("still ${why?.reason}", 1, Int::plus) }
                            }
                        }
                        sync {
                            judged.forEach { (text, why) -> if (text != null) reasons.merge("rewritten", 1, Int::plus) else if (why != null && why.reason !in RETRY_REASONS) reasons.merge(why.reason, 1, Int::plus) else if (why != null) reasons.merge("first try ${why.reason}", 1, Int::plus) }
                        }
                    }
                    // A rewrite nobody answered is not worth a meaning check: the batch goes unsaved and is asked again as a whole.
                    if (check && (answered || !adapt)) {
                        val judged = batch.filter { it.reference != null }
                        val bad = ArrayList<DubScript.Item>()
                        var checkAnswered = true
                        for (part in judged.chunked(CHECK_BATCH)) {
                            ctx.ensureActive()
                            val pairs = part.map { it.reference!! to (adapted[it.index] ?: it.text) }
                            val reply = ask(judgeModel ?: askModel, DubScript.judgeSystem(language), DubScript.judgeUser(pairs))
                            if (reply == null) { checkAnswered = false; sync { unchecked += part.size } }
                            DubScript.parseVerdicts(reply, part.size).forEachIndexed { i, b -> if (b) bad.add(part[i]) }
                        }
                        // A rewrite that was answered is kept even when its meaning check was not: dropping it would make the next try
                        // ask again, and a different rewrite is a new voice take for a line that may already be spoken.
                        if (!adapt) answered = checkAnswered
                        // Free local checks (English left in the line, a glossary term not used) send a line to repair even when the judge said OK.
                        val flagged = judged.filter { j -> bad.none { it.index == j.index } && DubScript.localFlag(adapted[j.index] ?: j.text, j.reference, glossary) }
                        sync { flaggedTotal += flagged.size }
                        bad.addAll(flagged)
                        for (part in bad.chunked(CHECK_BATCH)) {
                            ctx.ensureActive()
                            val req = part.map { Triple(it.reference!!, adapted[it.index] ?: it.text, it.maxChars) }
                            val reply = ask(askModel, DubScript.repairSystem(language, hint, background), DubScript.repairUser(req))
                            val fixed = DubScript.acceptRepair(req, reply)
                            part.forEachIndexed { i, item ->
                                // A line that stays bad goes back to the plain translation, which is safer than a drifted rewrite.
                                fixed[i]?.let { adapted[item.index] = it } ?: adapted.remove(item.index)
                            }
                        }
                        sync { judgedTotal += judged.size; badTotal += bad.size }
                    }
                    // A batch nobody answered is not saved as "unchanged": it stays to be asked next time. After two such
                    // batches the models are not answering, so the rest is left for the next try instead of waiting for each one.
                    if (!answered) {
                        // Unanswered because a provider could not take a request of this size (Groq's small minute budget): once, as two halves.
                        if (!isHalf && batch.size > HALVE_MIN && (tooBig() || notes?.sizeSkipped == true)) {
                            val mid = batch.size / 2
                            sync {
                                queue.addFirst(batch.subList(mid, batch.size) to true)
                                queue.addFirst(batch.subList(0, mid) to true)
                            }
                            DiagLog.log("dub", "script pass: a batch of ${batch.size} lines was too big for the providers that answered; asked again as two halves")
                            return@withContext
                        }
                        sync { failedBatches++ }
                        return@withContext
                    }
                    sync {
                        healthy = true
                        changes.putAll(adapted)
                        batch.forEach { known[it.index] = adapted[it.index] ?: it.text }
                        writeCache(file, items, known)
                    }
                }
            }
            while (queue.isNotEmpty() && failedBatches < 2) {
                ctx.ensureActive()
                val round = List(minOf(if (healthy) PARALLEL_BATCHES else 1, queue.size)) { queue.removeFirst() }
                clock.round(round) { (batch, isHalf) -> processBatch(batch, isHalf) }
            }
            clock.log()
            val left = todo.count { it.index !in known }
            if (left > 0 || unchecked > 0) DiagLog.log("dub", "script pass: $left of ${todo.size} lines not reworded this time" +
                (if (failedBatches > 0) " ($failedBatches batches got no answer${if (failedBatches >= 2) ", stopped asking" else ""}, they are asked again on the next try)" else "") +
                (if (unchecked > 0) ", $unchecked reworded lines were not meaning-checked (no answer)" else ""))
            if (adapt && reasons.isNotEmpty()) DiagLog.log("dub", "script pass: rewrite results ${reasons.entries.joinToString(", ") { "${it.key} ${it.value}" }}")
            if (check) DiagLog.log("dub", "meaning check: $judgedTotal lines, $badTotal sent to repair ($flaggedTotal by the local checks)")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagLog.log("dub", "script pass failed", e) }
        DubScript.apply(plan, changes)
    }

    private suspend fun ask(askModel: suspend (String, String) -> String?, system: String, user: String): String? =
        try { askModel(system, user) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private fun readTrack(orig: File?, spokenFile: File): List<Triple<Double, Double, String>> {
        if (orig == null || !orig.isFile || orig.absolutePath == spokenFile.absolutePath || orig.length() > 8L * 1024 * 1024) return emptyList()
        return runCatching { SrtCodec.parse(orig).map { Triple(it.startSec, it.endSec, it.original) } }.getOrDefault(emptyList())
    }

    /**
     * The saved wording belongs to the subtitle file and its line count only. It used to carry the two switches in its name, so
     * turning the meaning check on or off asked every line again and changed words that were already spoken. Files written
     * under the old names are copied to the new name the first time they are needed.
     */
    internal fun cacheFile(context: Context, videoId: String, source: DubSource, plan: DubPlan, legacyFlags: String? = null): File {
        val flags = if (legacyFlags == null) "" else "|$legacyFlags"
        val key = MessageDigest.getInstance("SHA-256").digest(
            "${source.file.absolutePath}|${source.length}|${source.modified}|${plan.lines.size}$flags".toByteArray()
        ).joinToString("") { "%02x".format(it) }.take(16)
        return File(File(context.filesDir, "dub-script").apply { mkdirs() }, "${videoId.filter { it.isLetterOrDigit() || it == '-' }}-$key.json")
    }

    private val LEGACY_FLAGS = listOf("true|true", "true|false", "false|true")

    private fun loadSaved(context: Context, videoId: String, source: DubSource, plan: DubPlan): Pair<File, Map<Int, Pair<String, String>>> {
        val file = cacheFile(context, videoId, source, plan)
        if (!file.isFile) {
            val old = LEGACY_FLAGS.map { cacheFile(context, videoId, source, plan, it) }.firstOrNull { it.isFile }
            if (old != null) runCatching { old.copyTo(file, overwrite = true) }
        }
        return file to readCache(file)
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
