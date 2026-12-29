package com.ahcrazy.video2.data

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import com.ahcrazy.video2.core.util.FrameTally
import com.ahcrazy.video2.core.util.StartReport

/**
 * Measures what the app feels like and writes it to the diagnostics log as `perf:` lines: how long a cold start takes until the
 * first frame and until the splash is gone, and, per screen, how many frames were slow. Nothing is uploaded; the numbers let a
 * phone (not a guess) say whether a change made the app smoother.
 */
object PerfTrace {
    private val tally = FrameTally()
    @Volatile private var screen = "start"
    internal val currentScreen: String get() = screen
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
            StartReport.line(build, marks)
        }
        DiagLog.log("perf", line)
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

    private var currentWindow: java.lang.ref.WeakReference<Window>? = null
    private var frameListener: Window.OnFrameMetricsAvailableListener? = null

    fun detach(window: Window) {
        if (currentWindow?.get() !== window) return
        frameListener?.let { runCatching { window.removeOnFrameMetricsAvailableListener(it) } }
        frameListener = null
        currentWindow = null
        frameThread?.quitSafely()
        frameThread = null
    }

    /** Starts counting the frames of [window] (once per process; the callback runs on its own thread, never the main one). */
    fun trackFrames(window: Window) {
        if (currentWindow?.get() === window) return
        currentWindow?.get()?.let(::detach)
        currentWindow = java.lang.ref.WeakReference(window)
        val thread = HandlerThread("frame-stats").also { it.start() }
        frameThread = thread
        lastReport = SystemClock.elapsedRealtime()
        runCatching {
            val callback = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
                // The metrics object is reused by the system: read it here and keep only the number.
                val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
                val late = if (Build.VERSION.SDK_INT >= 31) total > metrics.getMetric(FrameMetrics.DEADLINE) else null
                tally.add(screen, total / 1_000_000.0, late) { phaseText(metrics) }
                val now = SystemClock.elapsedRealtime()
                if (now - lastReport > REPORT_EVERY_MS) { lastReport = now; write(tally.report()) }
            }
            frameListener = callback
            window.addOnFrameMetricsAvailableListener(callback, Handler(thread.looper))
        }.onFailure { DiagLog.log("perf", "frame statistics unavailable", it) }
    }

    /**
     * Where the time of one frame went, in ms: delay (the main thread was busy with something else when the frame was due), input,
     * animation (Compose builds new screens here), layout (measure), draw (recording the drawing), sync (handing it to the render thread),
     * the commands plus buffer swap (the render thread's own part) and the GPU. Delay big: see the `main thread busy` lines of [MainWatch].
     * Animation, layout or draw big: the app's own screen code. Commands, swap or GPU big: too much to paint.
     */
    private fun phaseText(m: FrameMetrics): String {
        fun ms(metric: Int) = (m.getMetric(metric) / 1_000_000L).toString()
        val gpu = if (Build.VERSION.SDK_INT >= 31) ", gpu ${ms(FrameMetrics.GPU_DURATION)}" else ""
        return "delay ${ms(FrameMetrics.UNKNOWN_DELAY_DURATION)}, input ${ms(FrameMetrics.INPUT_HANDLING_DURATION)}, animation ${ms(FrameMetrics.ANIMATION_DURATION)}, " +
            "layout ${ms(FrameMetrics.LAYOUT_MEASURE_DURATION)}, draw ${ms(FrameMetrics.DRAW_DURATION)}, sync ${ms(FrameMetrics.SYNC_DURATION)}, " +
            "commands ${ms(FrameMetrics.COMMAND_ISSUE_DURATION)}, swap ${ms(FrameMetrics.SWAP_BUFFERS_DURATION)}$gpu"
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
