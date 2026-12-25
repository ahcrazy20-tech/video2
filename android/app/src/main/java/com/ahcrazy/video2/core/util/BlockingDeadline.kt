package com.ahcrazy.video2.core.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/**
 * A time limit that really cuts blocking code. `withTimeoutOrNull` around a blocking call (an HTTP request, `Thread.sleep` in a
 * retry back-off) only gave up AFTER the call had finished on its own: the 100 s limit of the dub's text steps held for as long as
 * the slowest provider chain took. Here the call runs interruptibly, so when the limit passes (or the caller is cancelled) the
 * thread is interrupted: sleeps stop at once and the next step of the chain sees the flag and stops.
 */
object BlockingDeadline {
    /**
     * Runs [block] on the IO threads and returns its answer, or null when it gave nothing or [timeoutMs] passed first.
     * [block] gets the caller's coroutine context (to check for cancellation inside). Other errors are thrown.
     */
    suspend fun <T : Any> run(timeoutMs: Long, block: (CoroutineContext) -> T?): T? = withTimeoutOrNull(timeoutMs) {
        val inner = currentCoroutineContext()
        runInterruptible(Dispatchers.IO) { block(inner) }
    }
}
