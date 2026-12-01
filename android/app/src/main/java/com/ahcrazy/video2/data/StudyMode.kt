package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.model.SubCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.coroutineContext

/** A note with the second it comes from (null if the model gave no usable time). */
data class StudyNote(val timeSec: Double?, val text: String)
/** A question card: tap to see the answer. */
data class StudyCard(val question: String, val answer: String, val timeSec: Double?)
data class StudyPack(val notes: List<StudyNote>, val cards: List<StudyCard>) {
    val isEmpty: Boolean get() = notes.isEmpty() && cards.isEmpty()

    fun toJson(): String = JSONObject()
        .put("notes", JSONArray(notes.map { JSONObject().put("t", it.timeSec ?: -1.0).put("text", it.text) }))
        .put("cards", JSONArray(cards.map { JSONObject().put("t", it.timeSec ?: -1.0).put("q", it.question).put("a", it.answer) }))
        .toString()

    companion object {
        /** Reads "mm:ss" or "h:mm:ss" (also with brackets); null if it is not a time. */
        fun seconds(raw: String?): Double? {
            val m = Regex("""(?:(\d{1,2}):)?(\d{1,3}):([0-5]\d)""").find(raw.orEmpty()) ?: return null
            val (h, mm, s) = m.destructured
            return ((h.toIntOrNull() ?: 0) * 3600 + mm.toInt() * 60 + s.toInt()).toDouble()
        }

        private fun time(o: JSONObject): Double? {
            val value = o.opt("t")
            return when (value) {
                is Number -> value.toDouble().takeIf { it >= 0 }
                is String -> seconds(value)
                else -> null
            }
        }

        /** Notes and cards from one or several AI replies (JSON, maybe wrapped in text). */
        fun parse(replies: List<String>): StudyPack {
            val notes = mutableListOf<StudyNote>()
            val cards = mutableListOf<StudyCard>()
            for (reply in replies) {
                val json = jsonObjectIn(reply) ?: continue
                json.optJSONArray("notes")?.let { a ->
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        val text = o.optString("text").trim()
                        if (text.isNotEmpty()) notes += StudyNote(time(o), text)
                    }
                }
                json.optJSONArray("cards")?.let { a ->
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        val q = o.optString("q").trim()
                        val answer = o.optString("a").trim()
                        if (q.isNotEmpty() && answer.isNotEmpty()) cards += StudyCard(q, answer, time(o))
                    }
                }
            }
            return StudyPack(notes.sortedBy { it.timeSec ?: Double.MAX_VALUE }, cards.sortedBy { it.timeSec ?: Double.MAX_VALUE })
        }

        fun fromJson(text: String): StudyPack = parse(listOf(text))
    }
}

/**
 * Study mode: notes with times and question cards for a lecture, in at most eight AI calls
 * (long videos are sampled evenly). The result is cached per video and language.
 */
internal suspend fun VideoAssistant.study(videoId: String, cues: List<SubCue>, language: String, cacheDir: File,
                                          onStep: (Int, Int) -> Unit): StudyPack = withContext(Dispatchers.IO) {
    val chunks = chunksOf(cues)
    val cache = File(cacheDir, "study-$videoId-$language-${chunks.joinToString("").hashCode()}.json")
    runCatching { if (cache.exists()) StudyPack.fromJson(cache.readText()).takeUnless { it.isEmpty } else null }.getOrNull()
        ?.let { return@withContext it }
    val picked = if (chunks.size <= 8) chunks else List(8) { chunks[it * (chunks.size - 1) / 7] }
    val task = guard + "Write in $language. You help a student. From this part of a lecture reply with ONLY a JSON object: " +
        "{\"notes\": [{\"t\": \"mm:ss\", \"text\": \"one key point\"}], \"cards\": [{\"t\": \"mm:ss\", \"q\": \"question\", \"a\": \"short answer\"}]}. " +
        "Give ${if (picked.size == 1) "8 to 12 notes and 6 to 10" else "3 to 5 notes and 2 to 4"} cards. " +
        "Use only times that appear in the input. No markdown."
    val replies = picked.mapIndexed { i, chunk ->
        coroutineContext.ensureActive()
        onStep(i + 1, picked.size)
        complete(task, chunk)
    }
    val pack = StudyPack.parse(replies)
    if (pack.isEmpty) throw IllegalStateException("الذكاء الاصطناعي رجّع رد مش مفهوم. جرّب تاني.")
    runCatching { cacheDir.mkdirs(); cache.writeText(pack.toJson()) }
    pack
}
