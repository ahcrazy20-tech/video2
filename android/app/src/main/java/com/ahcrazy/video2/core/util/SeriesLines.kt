package com.ahcrazy.video2.core.util

import com.ahcrazy.video2.core.model.SubCue
import java.io.File

/** A source line and the translation that was used for it in an earlier episode. */
data class PastLine(val source: String, val translation: String)

/** Near-match between lines, ignoring case, punctuation and word order. */
object LineMatch {
    const val THRESHOLD = 0.7
    private val split = Regex("""[^\p{L}\p{N}]+""")

    fun tokens(s: String): Set<String> = s.lowercase().split(split).filter { it.isNotEmpty() }.toSet()

    fun similarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val common = a.count { it in b }
        return common.toDouble() / (a.size + b.size - common)
    }
}

/**
 * Translations of earlier episodes of the same show (matched like [SeriesMemory]), so a catchphrase, a title or a repeated
 * sentence is translated the same way again. Plain text on the phone; only the few matching pairs go out as translation context.
 */
class SeriesLines(private val dir: File, private val maxLines: Int = 3_000) {
    private fun file(title: String) = SeriesKey.of(title)?.let { File(dir, "$it.tsv") }

    fun recall(title: String): List<PastLine> = runCatching {
        file(title)?.takeIf { it.isFile }?.readLines().orEmpty().mapNotNull { l ->
            l.split('\t', limit = 2).takeIf { it.size == 2 && it[0].isNotBlank() && it[1].isNotBlank() }?.let { PastLine(it[0], it[1]) }
        }
    }.getOrDefault(emptyList())

    fun remember(title: String, cues: List<SubCue>) {
        runCatching {
            val target = file(title) ?: return
            val fresh = cues.filter { it.translated.isNotBlank() && LineMatch.tokens(it.original).size >= 2 }
                .map { PastLine(clean(it.original), clean(it.translated)) }
            // Newest first, one entry per distinct source, capped.
            val merged = LinkedHashMap<String, PastLine>()
            for (p in fresh.reversed() + recall(title).reversed()) merged.putIfAbsent(LineMatch.tokens(p.source).sorted().joinToString(" "), p)
            val kept = merged.values.take(maxLines).toList().reversed()
            dir.mkdirs()
            target.writeText(kept.joinToString("\n") { it.source + "\t" + it.translation })
        }
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').trim()
}
