package com.ahcrazy.video2.core.net

/** The text of the daily key report: requests per key today, and which keys are out of quota right now. */
object UsageReport {
    private fun keyName(slot: String, ar: Boolean): String {
        val n = if (slot == "gemini") 1 else slot.removePrefix("gemini").toIntOrNull() ?: 0
        return if (n > 0) (if (ar) "مفتاح $n" else "Key $n") else slot
    }

    /** Null when nothing was spent today (no notification is worth sending). Otherwise title and body. */
    fun build(rows: List<UsageRow>, parked: List<Triple<String, String, Long>>, allKeys: List<String>, nowMs: Long, ar: Boolean): Pair<String, String>? {
        val total = rows.sumOf { it.requests }
        if (total == 0) return null
        val perKey = rows.groupBy { it.key }.mapValues { (_, r) -> r.sumOf { it.requests } to r.sumOf { it.limited } }
        val spentKeys = parked.filter { it.third > nowMs }.map { it.first }.distinct()
        val lines = perKey.entries.sortedBy { it.key }.map { (k, v) ->
            val note = if (v.second > 0) (if (ar) " (${v.second} اتحدّد)" else " (${v.second} limited)") else ""
            "${keyName(k, ar)}: ${v.first}$note"
        }
        val keys = allKeys.ifEmpty { perKey.keys.toList() }
        val free = keys.count { it !in spentKeys }
        val title = if (ar) "استهلاك مفاتيح Gemini النهارده: $total طلب" else "Gemini usage today: $total requests"
        val tail = if (ar) "مفاتيح لسه فيها كوتا: $free من ${keys.size}" else "Keys with quota left: $free of ${keys.size}"
        return title to (lines + tail).joinToString("\n")
    }
}
