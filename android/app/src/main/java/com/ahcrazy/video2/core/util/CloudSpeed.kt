package com.ahcrazy.video2.core.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicReference

/** The provider asked us to slow down (HTTP 429) or is briefly overloaded (503). */
class RateLimitException(message: String, val retryAfterMs: Long?) : IllegalStateException(message)

object CloudSpeed {
    /** Small on purpose: free provider tiers reject large bursts. */
    const val PARALLEL = 3
    private const val ATTEMPTS = 3
    private const val MAX_WAIT_MS = 20_000L

    /** Retry-After in seconds (may be fractional); null when absent or not a plain number. */
    fun retryAfterMs(header: String?): Long? = header?.trim()?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it >= 0 }?.let { (it * 1000).toLong() }

    /**
     * Waits and tries again after a rate limit. A long requested wait (for example an hourly
     * quota) is thrown at once so the caller can fail over or let the user resume later.
     */
    fun <T> retryRateLimit(sleep: (Long) -> Unit = Thread::sleep, block: () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: RateLimitException) {
                val wait = e.retryAfterMs ?: (2_000L shl (attempt - 1))
                if (attempt >= ATTEMPTS || wait > MAX_WAIT_MS) throw e
                sleep(wait.coerceAtLeast(500))
                attempt++
            }
        }
    }

    /**
     * Runs blocking [block] for every item, at most [limit] at a time, keeping the input order.
     * After a failure no new item starts, but running ones finish so their results can be saved;
     * the first failure is then thrown.
     */
    suspend fun <T, R> mapParallel(items: List<T>, limit: Int = PARALLEL, block: (Int, T) -> R): List<R> {
        val failure = AtomicReference<Exception?>(null)
        val gate = Semaphore(limit.coerceAtLeast(1))
        val results = coroutineScope {
            items.mapIndexed { i, item ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        ensureActive()
                        if (failure.get() != null) null else try {
                            Result.success(block(i, item))
                        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failure.compareAndSet(null, e)
                            null
                        }
                    }
                }
            }.awaitAll()
        }
        failure.get()?.let { throw it }
        return results.map { it!!.getOrThrow() }
    }
}
