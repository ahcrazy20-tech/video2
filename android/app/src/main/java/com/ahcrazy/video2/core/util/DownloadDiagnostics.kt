package com.ahcrazy.video2.core.util

import java.util.Locale

/** A short technical line shown under a failed transfer. Links are removed: they can carry access tokens. */
object DownloadDiagnostics {
    private val link = Regex("""(?i)\bhttps?://\S+|/\S*(\?|videoplayback)\S*""")

    fun line(error: Throwable, host: String?, partBytes: Map<String, Long>, version: String): String {
        val chain = generateSequence(error) { it.cause }.take(3).joinToString(" ← ") { e ->
            val message = e.message?.replace(link, "[link]")?.replace(Regex("\\s+"), " ")?.trim()?.take(120)
            e.javaClass.simpleName + if (message.isNullOrEmpty()) "" else ": $message"
        }
        val received = if (partBytes.isEmpty()) "0" else partBytes.entries.joinToString(", ") { (name, bytes) ->
            "$name ${String.format(Locale.ROOT, "%.2f", bytes / 1_000_000.0)} MB"
        }
        return listOfNotNull(chain, host?.let { "host $it" }, "got $received", "v$version").joinToString(" · ")
    }

    /** The technical line stored after the first line of a failed job's message, if any. */
    fun detail(errorMessage: String?): String? = errorMessage?.substringAfter('\n', "")?.trim()?.takeIf { it.isNotEmpty() }
}
