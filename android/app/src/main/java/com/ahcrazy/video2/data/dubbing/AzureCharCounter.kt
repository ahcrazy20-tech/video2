package com.ahcrazy.video2.data.dubbing

import android.content.SharedPreferences
import java.time.Instant
import java.time.ZoneOffset

/** Azure's free Speech tier allows 0.5M characters a month; stop a little before so the chain hands over to Edge without errors. */
internal const val AZURE_FREE_CHARS = 500_000L
internal const val AZURE_SAFE_CHARS = 480_000L

/**
 * Counts the characters sent to Azure in the current month (UTC, which is when Azure's free quota renews), kept on the
 * phone only. Holds a number and a month label, never text or keys.
 */
internal class AzureCharCounter(private val prefs: SharedPreferences?, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private var month = ""
    private var used = 0L

    init {
        synchronized(lock) {
            month = prefs?.getString("month", "").orEmpty()
            used = prefs?.getLong("chars", 0L) ?: 0L
            roll()
        }
    }

    private fun currentMonth() = Instant.ofEpochMilli(now()).atZone(ZoneOffset.UTC).toLocalDate().toString().take(7)

    private fun roll() {
        val m = currentMonth()
        if (m != month) { month = m; used = 0L }
    }

    fun used(): Long = synchronized(lock) { roll(); used }

    fun add(chars: Int) = synchronized(lock) {
        roll()
        used += chars.coerceAtLeast(0)
        prefs?.edit()?.putString("month", month)?.putLong("chars", used)?.apply()
        Unit
    }

    fun exhausted(limit: Long = AZURE_SAFE_CHARS): Boolean = used() >= limit
}
