package com.ahcrazy.video2.core.util

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A film another app (a file manager, «Open with») handed to Kadr. The copy runs on its own thread and, before this, ended with no
 * sign at all: the app stayed where it was and a refused or failed copy was swallowed. Now the root screen goes to the library when a
 * film arrives, and a failure is said out loud and written to the log.
 */
object IncomingFile {
    /** Set when a film has been copied into the library; the root screen clears it after showing the library. */
    val libraryWanted = MutableStateFlow(false)

    fun added() { libraryWanted.value = true }

    /** From this size on, the person is told the copy has started (a film of a few GB takes minutes before it shows up). */
    const val BIG_BYTES = 200L * 1024 * 1024

    /** The name the file manager shows, else the last piece of the address (`primary:Movies/a.mp4` gives `a.mp4`), else a plain word. */
    fun titleFor(displayName: String?, lastSegment: String?): String =
        displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: lastSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: "مستورد"

    /** A name that is safe as the end of a file name: no path pieces, no control characters, at most [MAX_NAME] characters with the extension kept. */
    fun fileName(title: String): String {
        val clean = title.map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("").trim().ifEmpty { "file" }
        if (clean.length <= MAX_NAME) return clean
        val dot = clean.lastIndexOf('.')
        val ext = if (dot > 0 && clean.length - dot <= 8) clean.substring(dot) else ""
        return clean.take(MAX_NAME - ext.length) + ext
    }

    private const val MAX_NAME = 120
}
