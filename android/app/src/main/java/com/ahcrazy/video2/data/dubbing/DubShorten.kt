package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.core.dubbing.DubFit
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.model.SubLang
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
 * Shortens only the dubbed lines that cannot be spoken in their slot even with a gentle speed-up. The subtitles stay as they
 * are: this changes the text that is spoken. Results are saved per source file, so a retry or a resumed run speaks the same words.
 * Without a saved language-model key, or when the models fail, the plan is returned unchanged and the old speed-up logic applies.
 */
internal object DubShorten {
    private const val BATCH = 25
    /** Batches asked at the same time once one of them was answered. */
    private const val PARALLEL_BATCHES = 3

    suspend fun apply(context: Context, translations: TranslationManager, videoId: String, source: DubSource, plan: DubPlan,
                      cacheOnly: Boolean = false): DubPlan =
        applyWith(context, { system, user -> translations.askAnyChat(system, user) }, videoId, source, plan, cacheOnly)

    /** The same steps with the model call handed in, so they can run in a unit test without a phone or a key. */
    internal suspend fun applyWith(context: Context, askModel: suspend (String, String) -> String?, videoId: String, source: DubSource,
                                   plan: DubPlan, cacheOnly: Boolean = false): DubPlan =
        withContext(Dispatchers.IO) {
            val candidates = DubFit.candidates(plan)
            // A line the last render had to speed up a lot is shortened to the length that speed would have needed (measured, not guessed).
            val measured = DubFast.load(context, videoId, plan, emptySet())
            val ctx = currentCoroutineContext()
            val language = SubLang.entries.firstOrNull { it.code == source.language }?.englishName?.takeIf { source.language != "auto" } ?: "the same language as the line"
            val file = cacheFile(context, videoId, source, plan)
            val saved = readCache(file)
            val changes = linkedMapOf<Int, String>()
            val todo = mutableListOf<DubFit.Candidate>()
            for (c in candidates) saved[c.index]?.takeIf { c.text == it.first }?.let { changes[c.index] = it.second } ?: todo.add(c)
            if (cacheOnly) return@withContext shortenMeasured(context, askModel, videoId, source, DubFit.apply(plan, changes), measured, ctx, language, true)
            // Saved after every batch (a timeout or stop keeps the finished ones), and a line the model answered for but left as
            // it was is saved as it was: asking again could shorten it differently, which is a new voice take for a spoken line.
            val known = LinkedHashMap<Int, String>(changes)
            var failed = 0
            // A few batches at a time once one was answered; until then one at a time, so models that answer nothing cost two requests.
            var healthy = false
            val clock = BatchClock("shorten", PARALLEL_BATCHES)
            val queue = ArrayDeque(todo.chunked(BATCH))
            while (queue.isNotEmpty() && failed < 2) {
                ctx.ensureActive()
                val round = List(minOf(if (healthy) PARALLEL_BATCHES else 1, queue.size)) { queue.removeFirst() }
                clock.round(round) { batch ->
                    val reply = try { askModel(DubFit.system(language), DubFit.user(batch)) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                    synchronized(known) {
                        if (reply == null) failed++
                        else {
                            DubFit.accept(batch, reply).forEachIndexed { i, text -> if (text != null) changes[batch[i].index] = text }
                            batch.forEach { known[it.index] = changes[it.index] ?: it.text }
                            writeCache(file, candidates, known)
                            healthy = true
                        }
                    }
                }
            }
            clock.log()
            val left = todo.count { it.index !in known }
            if (left > 0) DiagLog.log("dub", "shorten: $left of ${todo.size} long lines not shortened this time ($failed batches got no answer${if (failed >= 2) ", stopped asking" else ""}); they are asked again on the next try")
            shortenMeasured(context, askModel, videoId, source, DubFit.apply(plan, changes), measured, ctx, language, false)
        }

    /** Second round: lines that were really sped up in the last render, shortened by the measured squeeze (saved, so spoken once). */
    private suspend fun shortenMeasured(context: Context, askModel: suspend (String, String) -> String?, videoId: String, source: DubSource,
                                        plan: DubPlan, measured: Map<Int, Pair<String, Float>>, ctx: kotlin.coroutines.CoroutineContext,
                                        language: String, cacheOnly: Boolean): DubPlan {
        val file = File(File(context.filesDir, "dub-fit").apply { mkdirs() }, "m-" + cacheFile(context, videoId, source, plan).name)
        val saved = readCache(file)
        val changes = linkedMapOf<Int, String>()
        // Wording found by an earlier round always stays (a line already spoken with it must keep matching).
        for ((i, pair) in saved) if (plan.lines.getOrNull(i)?.text == pair.first) changes[i] = pair.second
        val todoAll = measured.mapNotNull { (i, m) ->
            val text = plan.lines.getOrNull(i)?.text ?: return@mapNotNull null
            if (text != m.first || i in changes) null else DubFit.Candidate(i, text, DubFit.measuredLimit(text, m.second))
        }
        if (todoAll.isEmpty() && changes.isEmpty()) return plan
        val todo = todoAll
        if (!cacheOnly && todo.isNotEmpty()) {
            val known = LinkedHashMap<Int, String>(changes)
            var failed = 0
            var healthy = false
            val clock = BatchClock("shorten rushed lines", PARALLEL_BATCHES)
            val queue = ArrayDeque(todo.chunked(BATCH))
            while (queue.isNotEmpty() && failed < 2) {
                ctx.ensureActive()
                val round = List(minOf(if (healthy) PARALLEL_BATCHES else 1, queue.size)) { queue.removeFirst() }
                clock.round(round) { batch ->
                    val reply = try { askModel(DubFit.system(language), DubFit.user(batch)) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    synchronized(known) {
                        if (reply == null) failed++
                        else {
                            DubFit.accept(batch, reply).forEachIndexed { i, text -> if (text != null) changes[batch[i].index] = text }
                            batch.forEach { known[it.index] = changes[it.index] ?: it.text }
                            writeCache(file, plan, known)
                            healthy = true
                        }
                    }
                }
            }
            clock.log()
            val left = todo.count { it.index !in known }
            if (left > 0) DiagLog.log("dub", "shorten: $left of ${todo.size} rushed lines not shortened this time ($failed batches got no answer${if (failed >= 2) ", stopped asking" else ""}); they are asked again on the next try")
        }
        if (changes.isNotEmpty()) DiagLog.log("dub", "shorten: ${changes.size} of ${todoAll.size} lines that were sped up in the last render now have shorter wording")
        return DubFit.apply(plan, changes)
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
        writeJson(file, o)
    }

    private fun writeCache(file: File, plan: DubPlan, changes: Map<Int, String>) = runCatching {
        val o = JSONObject()
        changes.forEach { (i, to) -> plan.lines.getOrNull(i)?.let { o.put(i.toString(), JSONObject().put("from", it.text).put("to", to)) } }
        writeJson(file, o)
    }

    private fun writeJson(file: File, o: JSONObject) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}

/** Remembers, per video, which lines the last render had to speed up a lot (and the text they had), for [DubShorten]. */
internal object DubFast {
    private fun file(context: Context, videoId: String) =
        File(File(context.filesDir, "dub-fast").apply { mkdirs() }, "${videoId.filter { it.isLetterOrDigit() || it == '-' }}.json")

    fun save(context: Context, videoId: String, plan: DubPlan, fast: Map<Int, Float>) {
        runCatching {
            // Keyed by the line's number, not its place in this plan: the rendered plan can have fewer lines than the one that is shortened.
            val byNumber = plan.lines.associateBy { it.number }
            val o = JSONObject()
            fast.forEach { (number, squeeze) -> byNumber[number]?.let { line -> o.put(number.toString(), JSONObject().put("text", line.text).put("squeeze", squeeze.toDouble())) } }
            file(context, videoId).writeText(o.toString())
        }
    }

    /** Plan index -> (the text that was spoken, how much it was sped up). Lines already handled by the first round are left out. */
    fun load(context: Context, videoId: String, plan: DubPlan, skip: Set<Int>): Map<Int, Pair<String, Float>> = runCatching {
        val f = file(context, videoId)
        if (!f.isFile) return emptyMap()
        val o = JSONObject(f.readText())
        val indexOf = plan.lines.withIndex().associate { it.value.number to it.index }
        o.keys().asSequence().mapNotNull { k ->
            val i = indexOf[k.toInt()] ?: return@mapNotNull null
            if (i in skip) return@mapNotNull null
            val e = o.getJSONObject(k)
            i to (e.getString("text") to e.getDouble("squeeze").toFloat())
        }.toMap()
    }.getOrDefault(emptyMap())
}
