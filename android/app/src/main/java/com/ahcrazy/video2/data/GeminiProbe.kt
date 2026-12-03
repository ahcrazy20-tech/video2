package com.ahcrazy.video2.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Checks that a Gemini key can see a model, with Google's model-metadata call (a plain GET: nothing is generated and no
 * free-tier request is spent). It shows which model names Google no longer knows (404) and which keys are rejected.
 */
internal object GeminiProbe {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    enum class Result { OK, MISSING, REJECTED, OTHER }

    fun check(secret: String, model: String): Pair<Result, String> {
        val req = Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models/$model")
            .header("x-goog-api-key", secret).get().build()
        return try {
            http.newCall(req).execute().use { res ->
                when {
                    res.isSuccessful -> Result.OK to "OK"
                    res.code == 404 -> Result.MISSING to "HTTP 404"
                    res.code == 400 || res.code == 401 || res.code == 403 -> Result.REJECTED to "HTTP ${res.code}"
                    else -> Result.OTHER to "HTTP ${res.code}"
                }
            }
        } catch (e: java.io.IOException) { Result.OTHER to "network" }
    }

    /** One line per model and one per key, in Arabic. [keys] are (slot name, secret); secrets never leave this function. */
    fun report(keys: List<Pair<String, String>>, models: List<String>): List<String> {
        if (keys.isEmpty()) return listOf("مفيش مفاتيح جمناي محفوظة.")
        val grid = keys.map { (_, secret) -> models.map { check(secret, it) } }
        val lines = ArrayList<String>()
        models.forEachIndexed { m, name ->
            val col = grid.map { it[m].first }
            lines += when {
                col.all { it == Result.OK } -> "✓ $name: موجود على كل المفاتيح"
                col.all { it == Result.MISSING } -> "✗ $name: جوجل مش لاقيه (404) على كل المفاتيح"
                col.any { it == Result.OK } -> "◐ $name: موجود على ${col.count { it == Result.OK }} من ${col.size} مفاتيح"
                else -> "✗ $name: مش متاح (${grid.map { it[m].second }.distinct().joinToString("، ")})"
            }
        }
        keys.forEachIndexed { k, (slot, _) ->
            val row = grid[k].map { it.first }
            val n = slot.removePrefix("gemini").toIntOrNull() ?: 1
            lines += when {
                row.any { it == Result.OK } -> "✓ مفتاح $n شغال"
                row.all { it == Result.REJECTED } -> "✗ مفتاح $n مرفوض (غلط أو متوقف)"
                else -> "✗ مفتاح $n مفيش اتصال أو رد غير متوقع"
            }
        }
        return lines
    }
}
