package com.ahcrazy.video2.data

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.ahcrazy.video2.core.util.StallText
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Names what keeps the main thread busy. Frame statistics say that a frame was late; when the time was lost before the frame even
 * started, or in the window of a bottom sheet (which has frames of its own), they cannot say why. While the app is on screen a small
 * thread asks the main thread for a sign of life: twice a second, and closely for two seconds after a touch, which is when screens
 * open and close. When no answer comes in time it notes what the main thread is doing and how long that took (`perf: main thread busy`).
 */
object MainWatch {
    private const val CALM_LIMIT_MS = 100L
    private const val CALM_EVERY_MS = 500L
    private const val TOUCH_LIMIT_MS = 40L
    private const val TOUCH_EVERY_MS = 16L
    private const val TOUCH_FOR_MS = 2_000L
    private const val MAX_LINES = 60

    private val linesLeft = AtomicInteger(MAX_LINES)
    private var watcher: Watcher? = null

    /** The app came on screen. */
    @Synchronized fun start() { if (watcher == null) watcher = Watcher().also { it.start() } }

    /** The app left the screen: nothing is watched in the background. */
    @Synchronized fun stop() { watcher?.quit(); watcher = null }

    /** The viewer touched the screen: look closely for a moment. */
    @Synchronized fun touched() { watcher?.lookClosely() }

    private class Watcher : Thread("main-watch") {
        private val main = Handler(Looper.getMainLooper())
        private val lock = Object()
        private var running = true
        private var closeUntil = 0L

        init { isDaemon = true }

        fun quit() = synchronized(lock) { running = false; lock.notifyAll() }

        fun lookClosely() = synchronized(lock) { closeUntil = SystemClock.uptimeMillis() + TOUCH_FOR_MS; lock.notifyAll() }

        override fun run() {
            runCatching {
                while (linesLeft.get() > 0) {
                    val close = synchronized(lock) { if (!running) return; SystemClock.uptimeMillis() < closeUntil }
                    ask(if (close) TOUCH_LIMIT_MS else CALM_LIMIT_MS)
                    synchronized(lock) {
                        if (!running) return
                        // A touch during the calm wait ends it early.
                        lock.wait(if (SystemClock.uptimeMillis() < closeUntil) TOUCH_EVERY_MS else CALM_EVERY_MS)
                    }
                }
            }
        }

        private fun ask(limitMs: Long) {
            val answered = CountDownLatch(1)
            val asked = SystemClock.uptimeMillis()
            main.post { answered.countDown() }
            if (answered.await(limitMs, TimeUnit.MILLISECONDS)) return
            val doing = StallText.describe(Looper.getMainLooper().thread.stackTrace)
            answered.await(10, TimeUnit.SECONDS)
            val took = SystemClock.uptimeMillis() - asked
            if (doing != null && linesLeft.getAndDecrement() > 0)
                DiagLog.log("perf", "main thread busy $took ms on ${PerfTrace.currentScreen}: $doing")
        }
    }
}
