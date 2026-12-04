package com.ahcrazy.video2.core.util

import java.io.File

/**
 * Learns from the user's manual fixes in the subtitle editor: when one short phrase of a translation was replaced by another,
 * that pair is remembered on the phone and handed to later translations as a preference. Only small, clean edits are
 * learned (a whole-sentence rewrite says nothing about word choice).
 */
object LearnedEdits {
    data class Fix(val from: String, val to: String)

    private const val MAX_RUN = 3
    private val token = Regex("""\s+""")
    private val trim = Regex("""^[\p{P}\p{S}]+|[\p{P}\p{S}]+$""")

    private fun words(text: String) = text.trim().split(token).filter { it.isNotEmpty() }

    /** The single changed phrase between [old] and [new] translations, or null when the edit is not a small word-choice fix. */
    fun diff(old: String, new: String): Fix? {
        val a = words(old)
        val b = words(new)
        if (a.isEmpty() || b.isEmpty() || a == b) return null
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
        val from = a.subList(head, a.size - tail).joinToString(" ").replace(trim, "")
        val to = b.subList(head, b.size - tail).joinToString(" ").replace(trim, "")
        val runA = a.size - tail - head
        val runB = b.size - tail - head
        if (from.isBlank() || to.isBlank() || from == to) return null
        if (runA > MAX_RUN || runB > MAX_RUN) return null
        return Fix(from, to)
    }
}

/** Plain text on the phone, newest fixes last; the oldest are dropped past [maxFixes]. */
class LearnedEditsStore(private val file: File, private val maxFixes: Int = 40) {
    private fun load(): List<LearnedEdits.Fix> = runCatching {
        file.takeIf { it.isFile }?.readLines().orEmpty().mapNotNull { l ->
            l.split('\t').takeIf { it.size == 2 && it[0].isNotBlank() && it[1].isNotBlank() }?.let { LearnedEdits.Fix(it[0], it[1]) }
        }
    }.getOrDefault(emptyList())

    fun learn(fix: LearnedEdits.Fix) {
        runCatching {
            val all = (load().filterNot { it.from == fix.from } + fix).takeLast(maxFixes)
            file.parentFile?.mkdirs()
            file.writeText(all.joinToString("\n") { "${it.from}\t${it.to}" })
        }
    }

    /** The preferences as translator context, or empty when nothing was learned. */
    fun notes(): String {
        val fixes = load()
        if (fixes.isEmpty()) return ""
        return "Wording the user corrected by hand in earlier subtitles (prefer the corrected wording):\n" +
            fixes.joinToString("\n") { "\"${it.from}\" -> \"${it.to}\"" }
    }
}
