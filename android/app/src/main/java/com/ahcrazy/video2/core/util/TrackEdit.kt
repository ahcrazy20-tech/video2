package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import java.util.Locale
import kotlin.math.roundToLong

/** Small pure helpers for editing a subtitle track by hand. */
object TrackEdit {
    /** 83.5 → "1:23.500"; one hour or more → "1:02:03.500". */
    fun formatTime(sec: Double): String {
        val ms = (sec.coerceAtLeast(0.0) * 1000).roundToLong()
        val h = ms / 3_600_000; val m = (ms / 60_000) % 60; val s = (ms / 1000) % 60; val milli = ms % 1000
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d.%03d", h, m, s, milli) else String.format(Locale.ROOT, "%d:%02d.%03d", m, s, milli)
    }

    /** "83.5", "1:23.5", "0:01:23.500" or "00:01:23,500" → seconds; null when it is not a time. */
    fun parseTime(text: String): Double? {
        val parts = text.trim().replace(',', '.').split(':')
        if (parts.isEmpty() || parts.size > 3) return null
        val nums = parts.map { it.trim().toDoubleOrNull()?.takeIf { v -> v.isFinite() && v >= 0 } ?: return null }
        return nums.fold(0.0) { acc, v -> acc * 60 + v }
    }

    /** Replaces line [index] (text, start, end); null if the times are not a valid span. Later lines are untouched. */
    fun edit(cues: List<SubCue>, index: Int, text: String, startSec: Double, endSec: Double): List<SubCue>? {
        if (index !in cues.indices || endSec <= startSec) return null
        return cues.mapIndexed { i, c -> if (i == index) c.copy(startSec = startSec, endSec = endSec, original = text.trim()) else c }
    }

    fun delete(cues: List<SubCue>, index: Int): List<SubCue> =
        if (index !in cues.indices) cues else cues.filterIndexed { i, _ -> i != index }.mapIndexed { i, c -> c.copy(index = i) }

    /** Lines in time order with fresh numbers (after hand edits). */
    fun normalized(cues: List<SubCue>): List<SubCue> = cues.filter { it.original.isNotBlank() && it.endSec > it.startSec }
        .sortedBy { it.startSec }.mapIndexed { i, c -> c.copy(index = i) }
}
