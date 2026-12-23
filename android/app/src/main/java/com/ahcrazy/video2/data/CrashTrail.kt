package com.ahcrazy.video2.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Why did the last run end? A native crash or a kill by the system leaves nothing in the app's own log, so the app writes
 * its current stage to a small file before risky work ([mark]) and, on the next start, reads Android's own record of how the
 * process ended ([report]) and writes both into the diagnostics log.
 */
internal object CrashTrail {
    private fun file(context: Context) = File(context.applicationContext.filesDir, "crash-trail.txt")

    /** Saved immediately (not buffered), so it survives a crash that comes right after. */
    fun mark(context: Context, stage: String) {
        runCatching { file(context).writeText("${System.currentTimeMillis()}|$stage") }
        runCatching { DiagLog.log("trail", stage) }
    }

    fun report(context: Context) {
        val app = context.applicationContext
        DiagLog.log("cpu", "${Build.MANUFACTURER} ${Build.MODEL} (${if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else ""}) ${CpuFeatures.describe()}")
        val trail = runCatching { file(app).readText() }.getOrNull()
        val prefs = app.getSharedPreferences("crash-trail", Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            if (trail != null) DiagLog.log("exit", "last stage before the previous run ended: ${describe(trail)}")
            return
        }
        runCatching {
            val seen = prefs.getLong("seen", 0L)
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val exits = am.getHistoricalProcessExitReasons(app.packageName, 0, 6).filter { it.timestamp > seen }
            for (e in exits.sortedBy { it.timestamp }) {
                // The user swiping the app away or the app's own update is normal, not a problem.
                val normal = e.reason == ApplicationExitInfo.REASON_USER_REQUESTED || e.reason == ApplicationExitInfo.REASON_EXIT_SELF
                DiagLog.log("exit", "${if (normal) "ended" else "DIED"}: process=${e.processName} reason=${reasonName(e.reason)} status=${e.status} " +
                    "importance=${e.importance} rss=${e.rss / 1024}MB description=${e.description.orEmpty()} at ${stamp(e.timestamp)}" +
                    (if (!normal && e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) " signal=${signalName(e.status)} trace=${tombstoneHints(e)}" else ""))
            }
            if (exits.isNotEmpty()) prefs.edit().putLong("seen", exits.maxOf { it.timestamp }).apply()
        }.onFailure { DiagLog.log("exit", "could not read the process exit record", it) }
        if (trail != null) DiagLog.log("exit", "last stage marked before the previous run ended: ${describe(trail)}")
    }

    private fun signalName(status: Int) = when (status) { 4 -> "SIGILL (illegal instruction)"; 6 -> "SIGABRT"; 7 -> "SIGBUS"; 11 -> "SIGSEGV"; else -> "signal $status" }

    /** A native crash leaves a tombstone (protobuf); its readable text names the library and function that failed. */
    private fun tombstoneHints(e: ApplicationExitInfo): String = runCatching {
        val bytes = e.traceInputStream?.use { it.readBytes() }?.let { if (it.size > 400_000) it.copyOf(400_000) else it } ?: return@runCatching "none"
        val text = String(bytes, Charsets.ISO_8859_1)
        val strings = Regex("[ -~]{6,}").findAll(text).map { it.value }
            .filter { s -> listOf("libonnxruntime", "libc.so", ".so", "Mlas", "Kleidi", "onnxruntime", "SIGILL", "ILL_", "Abort").any { s.contains(it) } }
            .distinct().take(14).toList()
        if (strings.isEmpty()) "no readable frames" else strings.joinToString(" | ").take(1800)
    }.getOrElse { "unreadable (${it.javaClass.simpleName})" }

    private fun describe(trail: String): String {
        val at = trail.substringBefore('|').toLongOrNull()
        return trail.substringAfter('|') + (at?.let { " (${stamp(it)})" } ?: "")
    }

    private fun stamp(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH (Java)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        else -> "OTHER($reason)"
    }
}
