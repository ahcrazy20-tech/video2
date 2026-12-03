package com.ahcrazy.video2.core.dubbing

/** What a dub does when Gemini's speech quota is spent before the dub is finished. */
internal enum class QuotaMode {
    /** Hand the speakers who still have lines to the backup voices right away. */
    SWITCH,
    /** Wait a while (see [GeminiOptions.quotaWaitMinutes]) and try Gemini again; the saved lines are kept either way. */
    WAIT,
}

internal val QUOTA_WAIT_CHOICES = listOf(5, 15, 30, 60, 120)
internal const val DEFAULT_QUOTA_WAIT_MINUTES = 30

/** Longest a single dub keeps waiting for Gemini (the phone's background wake lock is limited to six hours). */
internal const val MAX_QUOTA_WAIT_TOTAL_MS = 6L * 60 * 60_000L

/** Steps to the next/previous allowed wait; stays on the same value at either end. */
internal fun stepQuotaWait(current: Int, up: Boolean): Int {
    val i = QUOTA_WAIT_CHOICES.indexOf(current).let { if (it < 0) QUOTA_WAIT_CHOICES.indexOf(DEFAULT_QUOTA_WAIT_MINUTES) else it }
    return QUOTA_WAIT_CHOICES[(if (up) i + 1 else i - 1).coerceIn(QUOTA_WAIT_CHOICES.indices)]
}

internal fun quotaModeOf(name: String?): QuotaMode = QuotaMode.entries.firstOrNull { it.name == name } ?: QuotaMode.SWITCH
