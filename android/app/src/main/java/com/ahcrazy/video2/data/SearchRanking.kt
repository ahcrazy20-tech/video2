package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.util.MagicQuery
import com.ahcrazy.video2.core.util.MagicDuration
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.math.abs

private val marks = Regex("[ـً-ٰٟ]")
private val spaces = Regex("[^\\p{L}\\p{N}]+")
internal fun searchWords(s: String) = MagicQuery.normalizeDigits(s.lowercase()).replace(marks, "")
    .replace('إ','ا').replace('آ','ا').replace('أ','ا').replace('ى','ي').replace(spaces, " ").trim()

internal fun rankMagic(rows: List<MagicResult>, q: MagicQuery): List<MagicResult> {
    val must = q.mustContain.map(::searchWords).filter(String::isNotBlank)
    val exclude = q.excluded.map(::searchWords).filter(String::isNotBlank)
    val hosts = q.hosts.map { it.lowercase().trim('.').removePrefix("www.") }
    val needle = searchWords(q.terms)
    val tokens = needle.split(' ').filter(String::isNotBlank).distinct()
    val scored = rows.mapNotNull { row ->
        val url = row.pageUrl.toHttpUrlOrNull() ?: return@mapNotNull null
        if (hosts.isNotEmpty() && hosts.none { url.host == it || url.host.endsWith(".$it") }) return@mapNotNull null
        val title = searchWords(row.title)
        if (!MagicDuration.inBounds(row.durationSec, q) || must.any { it !in title } || exclude.any { it in title } ||
            (q.year != null && q.year.toString() !in title.split(' '))) return@mapNotNull null
        val score = (if (title == needle) 100 else if (needle in title) 40 else 0) + tokens.count { it in title } * 5
        row to score
    }.distinctBy { it.first.pageUrl.substringBefore('#') }
    return when (q.sort) {
        MagicQuery.Sort.VIEWS -> scored.sortedByDescending { it.first.views ?: -1L }
        MagicQuery.Sort.DURATION -> scored.sortedByDescending { it.first.durationSec ?: -1.0 }
        else -> scored.sortedWith(compareBy<Pair<MagicResult, Int>> {
            val target = q.targetDuration
            val duration = it.first.durationSec
            if (target == null) 0.0 else if (duration == null) Double.MAX_VALUE else abs(duration - target)
        }.thenByDescending { it.second })
    }.map { it.first }
}
