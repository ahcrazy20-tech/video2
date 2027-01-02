package com.ahcrazy.video2.core.util

import java.io.File
import java.security.MessageDigest

/** A stable name for "the same series" taken from a video title, or null when the title is too generic to group on. */
object SeriesKey {
    private val episode = Regex("""(?ix)
        \bs\d{1,2}\s*e\d{1,3}\b | \bseason\s*\d+ | \bepisode\s*\d+ | \bep\.?\s*\d+ | \be\d{1,3}\b |
        الحلقة\s*[\d٠-٩]+ | الموسم\s*[\d٠-٩]+ | حلقة\s*[\d٠-٩]+ | part\s*\d+ | الجزء\s*[\d٠-٩]+""")
    private val noise = Regex("""(?i)\b(1080p|720p|480p|2160p|4k|hd|fhd|webrip|web-dl|bluray|x264|x265|hevc|mp4|mkv|مترجم|مدبلج)\b""")

    fun of(title: String): String? {
        val cleaned = title.substringBeforeLast('.', title).let { if (it.length >= 3) it else title }
            .replace(episode, " ").replace(noise, " ").replace(Regex("""[\d٠-٩]+"""), " ")
            .replace(Regex("""[^\p{L}\s]"""), " ").replace(Regex("""\s+"""), " ").trim().lowercase()
        if (cleaned.length < 3) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(cleaned.toByteArray()).joinToString("") { "%02x".format(it) }
        return digest.take(16)
    }
}

/**
 * Names and terms noted for earlier episodes of a series, so the next episode's translation keeps the same spellings.
 * Plain text kept on the phone; nothing is sent anywhere except as translation context the job already sends.
 */
class SeriesMemory(private val dir: File, private val maxChars: Int = 2_400) {
    private fun file(title: String) = SeriesKey.of(title)?.let { File(dir, "$it.txt") }

    fun recall(title: String): String = runCatching { file(title)?.takeIf { it.isFile }?.readText().orEmpty() }.getOrDefault("")

    fun remember(title: String, notes: String) {
        runCatching {
            val target = file(title) ?: return
            val seen = LinkedHashSet<String>()
            (recall(title).lines() + notes.lines()).map { it.trim() }.filter { it.isNotEmpty() }.forEach { seen += it }
            // Keep pinned character/glossary lines (`=` or `:`) ahead of free-form notes so core names are never evicted.
            val pinned = seen.filter { '=' in it || ':' in it }
            val other = seen.filterNot { '=' in it || ':' in it }
            val kept = ArrayList<String>()
            var size = 0
            for (line in pinned.reversed()) {
                if (size + line.length + 1 > maxChars) break
                kept.add(0, line); size += line.length + 1
            }
            for (line in other.reversed()) {
                if (size + line.length + 1 > maxChars) break
                kept.add(line); size += line.length + 1
            }
            dir.mkdirs()
            target.writeText(kept.joinToString("\n"))
        }
    }

    /** The notes to give the translator: what earlier episodes noted (without repeats) followed by this episode's own notes. */
    fun withMemory(title: String, own: String): String {
        val ownLines = own.lines().map { it.trim() }.toSet()
        val prior = recall(title).lines().map { it.trim() }.filter { it.isNotEmpty() && it !in ownLines }.joinToString("\n")
        return if (prior.isBlank()) own else "Names and terms from earlier episodes of this series (keep them consistent):\n$prior\n\nThis episode:\n$own"
    }
}
