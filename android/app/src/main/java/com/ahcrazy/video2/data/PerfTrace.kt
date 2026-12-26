package com.ahcrazy.video2.data

import android.app.Activity
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import com.ahcrazy.video2.core.util.FrameTally

/**
 * Measures what the app feels like and writes it to the diagnostics log as `perf:` lines: how long a cold start takes until the
 * first frame and until the splash is gone, and, per screen, how many frames were slow. Nothing is uploaded; the numbers let a
 * phone (not a guess) say whether a change made the app smoother.
 */
object PerfTrace {
    private val tally = FrameTally()
    @Volatile private var screen = "start"
    @Volatile private var lastReport = 0L

    // ---- cold start ----
    private val marks = ArrayList<Pair<String, Long>>()
    private var startLogged = false

    /** Milliseconds since this process was created by the system. */
    private fun sinceProcessStart(): Long = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()

    /** Remember a point of the cold start ("application", "first frame", ...). Marks after the start report are ignored. */
    fun mark(name: String) {
        synchronized(marks) { if (!startLogged) { marks.add(name to sinceProcessStart()) } }
    }

    /** Writes the cold-start line once; later calls do nothing. */
    fun reportStart(build: String) {
        val line = synchronized(marks) {
            if (startLogged) return
            startLogged = true
            marks.joinToString(", ") { (name, at) -> "$name +$at ms" }
        }
        DiagLog.log("perf", "cold start (build $build): $line")
    }

    /** The first frame of the main window (called once from the activity). */
    fun markFirstFrame(activity: Activity) {
        val decor = activity.window.decorView
        decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                decor.viewTreeObserver.removeOnPreDrawListener(this)
                mark("first frame")
                return true
            }
        })
    }

    // ---- frames ----
    private var frameThread: HandlerThread? = null

    /** Starts counting the frames of [window] (once per process; the callback runs on its own thread, never the main one). */
    fun trackFrames(window: Window) {
        if (frameThread != null) return
        val thread = HandlerThread("frame-stats").also { it.start() }
        frameThread = thread
        lastReport = SystemClock.elapsedRealtime()
        runCatching {
            window.addOnFrameMetricsAvailableListener({ _, metrics, _ ->
                // The metrics object is reused by the system: read it here and keep only the number.
                tally.add(screen, metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0) { phaseText(metrics) }
                val now = SystemClock.elapsedRealtime()
                if (now - lastReport > REPORT_EVERY_MS) { lastReport = now; write(tally.report()) }
            }, Handler(thread.looper))
        }.onFailure { DiagLog.log("perf", "frame statistics unavailable", it) }
    }

    /**
     * Where the time of one frame went, in ms: input, animation, layout (measure), draw (recording the drawing), sync (handing it to the
     * render thread) and the commands plus buffer swap (the render thread's own part). The tell-tale of a slow frame: layout or draw big
     * means the app's own screen code, commands or swap big means too much to paint.
     */
    private fun phaseText(m: FrameMetrics): String {
        fun ms(metric: Int) = (m.getMetric(metric) / 1_000_000L).toString()
        return "input ${ms(FrameMetrics.INPUT_HANDLING_DURATION)}, animation ${ms(FrameMetrics.ANIMATION_DURATION)}, " +
            "layout ${ms(FrameMetrics.LAYOUT_MEASURE_DURATION)}, draw ${ms(FrameMetrics.DRAW_DURATION)}, sync ${ms(FrameMetrics.SYNC_DURATION)}, " +
            "commands ${ms(FrameMetrics.COMMAND_ISSUE_DURATION)}, swap ${ms(FrameMetrics.SWAP_BUFFERS_DURATION)}"
    }

    /** The screen the next frames belong to ("library", "player", ...). The old screen's numbers are written when it has enough frames. */
    fun setScreen(name: String) {
        if (name == screen) return
        screen = name
        write(tally.report())
    }

    /** Writes everything counted so far (the app is going to the background). */
    fun flush() = write(tally.flush())

    private fun write(lines: List<String>) = lines.forEach { DiagLog.log("perf", it) }

    private const val REPORT_EVERY_MS = 120_000L
}
