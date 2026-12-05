package com.ahcrazy.video2.core.net

import java.io.File
import java.security.MessageDigest

/**
 * Remembers translated batches on disk so the same lines, translated again with the same settings and context
 * (a retry, a redo, a re-run after a crash or quota stop), never cost a request twice. Bounded: the oldest entries go first.
 */
class TranslationCache(private val dir: File, private val maxEntries: Int = 4000) {
    private fun name(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun encode(lines: List<String>) = lines.joinToString("\n") { it.replace("\\", "\\\\").replace("\n", "\\n") }
    private fun decode(text: String): List<String> = text.split("\n").map { line ->
        val sb = StringBuilder(); var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\\' && i + 1 < line.length) { sb.append(if (line[i + 1] == 'n') '\n' else line[i + 1]); i += 2 } else { sb.append(c); i++ }
        }
        sb.toString()
    }

    /** The saved translation for [key] when it has exactly [expected] non-blank lines, else null. */
    fun get(key: String, expected: Int): List<String>? = runCatching {
        val f = File(dir, name(key))
        if (!f.isFile) return null
        decode(f.readText()).takeIf { it.size == expected && it.all { l -> l.isNotBlank() } }?.also { f.setLastModified(System.currentTimeMillis()) }
    }.getOrNull()

    fun put(key: String, lines: List<String>) {
        runCatching {
            if (lines.isEmpty() || lines.any { it.isBlank() }) return
            dir.mkdirs()
            val f = File(dir, name(key))
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(encode(lines))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            prune()
        }
    }

    private fun prune() {
        val files = dir.listFiles { x -> x.isFile && !x.name.endsWith(".tmp") } ?: return
        if (files.size <= maxEntries) return
        files.sortedBy { it.lastModified() }.take(files.size - maxEntries).forEach { it.delete() }
    }

    companion object {
        /** The cache key of one batch: language pair, what the translator is told, and the exact source lines. */
        fun key(source: String, target: String, system: String, lines: List<String>): String =
            listOf(source, target, system, lines.joinToString("\u0001")).joinToString("\u0002")
    }
}
