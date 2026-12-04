package com.ahcrazy.video2.core.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Pure helpers of the on-device diagnostic log: what a line looks like and how secrets are removed from it. */
internal object DiagText {
    // Provider key shapes and "key=" style parameters. A key must never reach the log, even by accident in an error text.
    private val secrets = listOf(
        Regex("AIza[0-9A-Za-z_\\-]{20,}"),
        Regex("gsk_[0-9A-Za-z]{8,}"),
        Regex("(?i)(api[-_]?key|key|token|authorization|bearer|subscription-key|secret)([\"'=: ]+)[A-Za-z0-9._~+/\\-]{12,}"),
    )

    fun scrub(text: String): String = secrets.fold(text) { acc, rx ->
        rx.replace(acc) { m -> if (m.groupValues.size > 2) m.groupValues[1] + m.groupValues[2] + "***" else "***" }
    }

    /** One log line, one line only (newlines inside the message become spaces), secrets removed, capped in length. */
    fun line(timeMs: Long, tag: String, message: String, maxChars: Int = 600): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(timeMs))
        val flat = scrub(message).replace('\n', ' ').replace('\r', ' ').trim()
        return "$stamp $tag ${if (flat.length > maxChars) flat.take(maxChars) + "…" else flat}"
    }

    /** A short description of a failure: the exception class and message, then the first frames of its stack. */
    fun describe(error: Throwable, frames: Int = 4): String {
        val root = generateSequence(error) { it.cause?.takeIf { c -> c !== it } }.take(5).last()
        val head = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
        val cause = if (root !== error) " <- ${root.javaClass.simpleName}: ${root.message.orEmpty()}" else ""
        val where = error.stackTrace.take(frames).joinToString(" | ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        return "$head$cause @ $where"
    }

    fun tail(text: String, lines: Int): String = text.lineSequence().filter { it.isNotBlank() }.toList().takeLast(lines).joinToString("\n")
}
