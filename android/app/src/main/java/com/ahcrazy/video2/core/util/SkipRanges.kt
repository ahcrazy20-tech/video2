package com.ahcrazy.video2.core.util

/**
 * Parts of a show that repeat in every episode (opening titles, "previously on…"), saved once per show as "startMs-endMs"
 * pairs so the player can offer a Skip button at the same place in the next episodes.
 */
object SkipRanges {
    private const val MAX_RANGES = 6
    private const val MIN_LENGTH_MS = 3_000L

    fun parse(text: String?): List<LongRange> = text.orEmpty().split(',').mapNotNull { part ->
        val bits = part.trim().split('-')
        val a = bits.getOrNull(0)?.toLongOrNull()
        val b = bits.getOrNull(1)?.toLongOrNull()
        if (bits.size == 2 && a != null && b != null && a >= 0 && b - a >= MIN_LENGTH_MS) a..b else null
    }

    fun format(ranges: List<LongRange>): String = ranges.joinToString(",") { "${it.first}-${it.last}" }

    /** Adds a part; one that overlaps an older part replaces it, and at most six are kept (newest win). */
    fun add(ranges: List<LongRange>, startMs: Long, endMs: Long): List<LongRange> {
        if (startMs < 0 || endMs - startMs < MIN_LENGTH_MS) return ranges
        val fresh = startMs..endMs
        val kept = ranges.filter { it.last < fresh.first || it.first > fresh.last }
        return (kept + listOf(fresh)).sortedBy { it.first }.takeLast(MAX_RANGES)
    }

    /** The saved part the player is inside, leaving the last half second so it does not flash at the very end. */
    fun activeAt(ranges: List<LongRange>, positionMs: Long): LongRange? =
        ranges.firstOrNull { positionMs >= it.first - 1_000L && positionMs < it.last - 500L }
}
