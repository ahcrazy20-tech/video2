package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.util.DiagText
import java.io.File

/**
 * A small rolling log kept on the phone only (never uploaded): crashes and the failures people could not see the reason
 * for. Keys and tokens are scrubbed from every line. Two files of at most [MAX_BYTES] each, so it can never grow.
 * Before [init] every call does nothing.
 */
object DiagLog {
    private const val MAX_BYTES = 192 * 1024L
    private val lock = Any()
    @Volatile private var dir: File? = null

    fun init(context: Context) { dir = File(context.applicationContext.filesDir, "diag").also { it.mkdirs() } }

    fun log(tag: String, message: String) = write(DiagText.line(System.currentTimeMillis(), tag, message))

    fun log(tag: String, message: String, error: Throwable) =
        write(DiagText.line(System.currentTimeMillis(), tag, "$message — ${DiagText.describe(error)}", maxChars = 900))

    private fun write(line: String) {
        val d = dir ?: return
        runCatching {
            synchronized(lock) {
                val current = File(d, "diag.log")
                if (current.length() > MAX_BYTES) {
                    val old = File(d, "diag.old.log")
                    old.delete()
                    current.renameTo(old)
                }
                current.appendText(line + "\n")
            }
        }
    }

    /** The newest [lines] lines (older file first), for the "share diagnostics" button. */
    fun recent(lines: Int = 250): String {
        val d = dir ?: return ""
        return runCatching {
            synchronized(lock) {
                val text = listOf("diag.old.log", "diag.log").joinToString("\n") { File(d, it).takeIf(File::isFile)?.readText().orEmpty() }
                DiagText.tail(text, lines)
            }
        }.getOrDefault("")
    }

    fun clear() { runCatching { synchronized(lock) { dir?.listFiles()?.forEach { it.delete() } } } }
}
