package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.ModelChain

/**
 * Other Gemini-API text models that may give extra free quota (per Google's pricing page and third-party limit tables,
 * not confirmed for this user's projects). A model joins the rotation only after one tiny real request got an answer
 * from one of the user's keys; the result is saved on the phone and applied at start-up.
 */
internal object ExtraModels {
    /** Gemma 4 is listed with a far larger free daily limit; the 2.5 models return 404 for new users but are tried anyway. */
    val CANDIDATES = listOf("gemma-4-31b-it", "gemma-4-26b-a4b-it", "gemini-2.5-flash-lite", "gemini-2.5-flash")
    private const val PREFS = "gemini-extra-models"

    fun load(context: Context) {
        ModelChain.verifiedExtras = CANDIDATES.filter { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(it, false) }
    }

    /** Runs [probe] by itself at most once a day (and once right after an update), so nobody has to find a button. */
    fun probeIfDue(context: Context, settings: AppSettings, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (now - prefs.getLong("lastProbe", 0L) < 24 * 3_600_000L) return
        val keys = AppSettings.geminiSlots.mapNotNull { settings.getKey(it) }.distinct()
        if (keys.isEmpty()) return
        probe(context, keys)
        prefs.edit().putLong("lastProbe", now).apply()
    }

    /** Tries each candidate with one tiny request on each key until one answers; saves and applies the verified set. */
    fun probe(context: Context, keys: List<String>, chat: ChatClient = ChatClient()): List<String> {
        if (keys.isEmpty()) return emptyList()
        val lines = ArrayList<String>()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for (model in CANDIDATES) {
            var ok = false
            var note = ""
            for (key in keys) {
                val t0 = System.nanoTime()
                val r = chat.geminiAttempt(key, model, "Answer with one word.", "Say OK.")
                val ms = (System.nanoTime() - t0) / 1_000_000
                if (r is com.ahcrazy.video2.data.GeminiAttempt.Text) { ok = true; note = "$ms ms"; break }
                note = (r as? com.ahcrazy.video2.data.GeminiAttempt.Error)?.status?.let { "HTTP $it" } ?: "?"
            }
            prefs.putBoolean(model, ok)
            lines += if (ok) "✓ $model: اشتغل ($note) واتضاف للدوران كاحتياطي للنصوص" else "✗ $model: ما اشتغلش ($note)، مش هيتستخدم"
        }
        prefs.apply()
        load(context)
        return lines
    }
}
