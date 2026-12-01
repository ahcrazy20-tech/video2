package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.core.net.KeyTestStore

/** A saved Gemini key as the user sees it: their own note and, if a key test found it, the Google project number. */
internal data class GeminiKeyInfo(val slot: String, val label: String, val project: String?)

/** Notes the user writes next to a Gemini key (for example "Account A"). Never holds the key itself. */
internal class GeminiKeyMeta(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("gemini-key-meta", Context.MODE_PRIVATE)
    fun label(slot: String): String = prefs.getString("label.$slot", null).orEmpty()
    fun setLabel(slot: String, label: String) {
        val clean = label.trim().take(MAX_LABEL)
        prefs.edit().apply { if (clean.isEmpty()) remove("label.$slot") else putString("label.$slot", clean) }.apply()
    }
    companion object { const val MAX_LABEL = 40 }
}

internal fun geminiKeyInfos(ctx: Context, slots: List<String>): List<GeminiKeyInfo> {
    val meta = GeminiKeyMeta(ctx)
    val tests = KeyTestStore(ctx)
    return slots.map { GeminiKeyInfo(it, meta.label(it), tests.load(it)?.project) }
}

/** Keys whose tests showed the same project number: they share one quota per model. */
internal fun sharedProjectGroups(infos: List<GeminiKeyInfo>): List<List<GeminiKeyInfo>> =
    infos.filter { it.project != null }.groupBy { it.project }.values.filter { it.size > 1 }
