package com.ahcrazy.video2.core.util

/** Turns a stack trace of the main thread, taken while it did not answer, into one short line that names what it was doing. */
object StallText {
    private const val APP = "com.ahcrazy.video2."
    private const val APP_FRAMES = 4
    private const val OTHER_FRAMES = 3

    /** Null when the thread was only waiting for its next message (nothing was blocking it, e.g. it waited for the display). */
    fun describe(stack: Array<StackTraceElement>): String? {
        if (stack.isEmpty() || stack.first().className == "android.os.MessageQueue") return null
        val top = stack.first()
        val app = stack.filter { it.className.startsWith(APP) }.map(::short).distinct().take(APP_FRAMES)
        val from = app.ifEmpty { stack.drop(1).filterNot { it.className.startsWith("java.") }.map(::short).distinct().take(OTHER_FRAMES) }
        return "at ${short(top)}" + if (from.isEmpty()) "" else ", from ${from.joinToString(" < ")}"
    }

    private fun short(e: StackTraceElement) = e.className.removePrefix(APP).substringBefore("\$\$Lambda") + "." + e.methodName
}
