package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.util.Flashcard
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The saved review cards, one small file in the app's private folder. */
class FlashcardStore(context: Context) {
    private val file = File(context.applicationContext.filesDir, "flashcards.json")

    @Synchronized fun load(): List<Flashcard> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val front = o.optString("f")
            val back = o.optString("b")
            if (front.isBlank() || back.isBlank()) null
            else Flashcard(o.optString("id"), front, back, o.optString("s"), o.optInt("box"), o.optLong("due"))
        }
    }.getOrDefault(emptyList())

    @Synchronized fun save(cards: List<Flashcard>) {
        runCatching {
            val arr = JSONArray(cards.map { JSONObject().put("id", it.id).put("f", it.front).put("b", it.back).put("s", it.source).put("box", it.box).put("due", it.dueMs) })
            val tmp = File(file.parentFile, "flashcards.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) tmp.delete()
        }
    }
}
