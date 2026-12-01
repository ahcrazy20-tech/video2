package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.data.dubbing.GeminiDubRouter
import com.ahcrazy.video2.data.dubbing.GeminiHttpFailure
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.data.dubbing.GeminiQuota
import com.ahcrazy.video2.data.dubbing.GeminiQuotaKind
import com.ahcrazy.video2.data.dubbing.GeminiRoutingEvent
import com.ahcrazy.video2.data.dubbing.GeminiTask
import com.ahcrazy.video2.data.dubbing.nextGeminiDailyReset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pacing, per-minute backoff, daily-limit detection and key rotation, all on a virtual clock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DubRateLimitTest {
    private val perMinute = GeminiQuota(GeminiQuotaKind.SHORT, false, null, null)
    private val daily = GeminiQuota(GeminiQuotaKind.DAILY, false, null, null)

    private fun limit(model: GeminiDubModel, quota: GeminiQuota, line: Int? = 3) =
        GeminiHttpFailure(DubIssue.GEMINI_LIMIT, line, model, 429, quota)

    private class Clock { var now = 0L }

    @Test fun aPerMinuteLimitWaitsAndRetriesTheSameRequestInsteadOfFailing() = runBlocking<Unit> {
        val clock = Clock()
        val waits = mutableListOf<Long>()
        val router = GeminiDubRouter(false, pause = { waits += it; clock.now += it }, clock = { clock.now })
        var calls = 0
        val result = router.run(GeminiTask.SPEECH) { model ->
            if (++calls <= 3) throw limit(model, perMinute)
            "line 15 done"
        }
        assertEquals("line 15 done", result)
        assertEquals(4, calls)
        // 60 s first, then growing and capped at two minutes.
        assertEquals(listOf(60_250L, 90_375L, 120_000L), waits)
    }

    @Test fun theWaitFollowsGooglesOwnHintWhenItIsShorterThanAMinute() = runBlocking<Unit> {
        val waits = mutableListOf<Long>()
        val router = GeminiDubRouter(false, pause = { waits += it })
        var calls = 0
        router.run(GeminiTask.SPEECH) { model ->
            if (++calls == 1) throw limit(model, GeminiQuota(GeminiQuotaKind.SHORT, false, 7_000, null))
        }
        assertEquals(listOf(7_250L), waits)
    }

    @Test fun pacingKeepsRequestsAtAboutThirteenPerMinute() = runBlocking<Unit> {
        val clock = Clock()
        val sent = mutableListOf<Long>()
        val router = GeminiDubRouter(false, pause = { clock.now += it }, clock = { clock.now }, basePaceMs = 4_500)
        repeat(14) { router.run(GeminiTask.SPEECH) { sent += clock.now } }
        assertEquals(0L, sent.first())
        assertTrue(sent.zipWithNext { a, b -> b - a }.all { it >= 4_500 })
        assertEquals(1, sent.count { it < 4_500 })
        // No window of 60 s ever holds more than 14 requests.
        assertTrue(sent.all { start -> sent.count { it >= start && it < start + 60_000 } <= 14 })
    }

    @Test fun routinePacingIsSilentButARateLimitWaitShowsACountdown() = runBlocking<Unit> {
        val clock = Clock()
        val events = mutableListOf<GeminiRoutingEvent?>()
        var wall = 1_000_000L
        val router = GeminiDubRouter(false, update = { events += it }, pause = { clock.now += it; wall += it },
            clock = { clock.now }, basePaceMs = 4_500, wallClock = { wall })
        router.run(GeminiTask.SPEECH) { }
        router.run(GeminiTask.SPEECH) { }
        assertTrue(events.isEmpty())
        var calls = 0
        router.run(GeminiTask.SPEECH) { model -> if (++calls == 1) throw limit(model, perMinute) }
        val waiting = events.filterIsInstance<GeminiRoutingEvent.Waiting>().single()
        assertEquals(61, waiting.seconds)
        assertTrue(waiting.untilMs > 1_000_000L)
        assertNull(events.last())
    }

    @Test fun aDailyLimitMovesToTheNextKeyAtOnceAndKeepsUsingIt() = runBlocking<Unit> {
        val pool = GeminiKeyPool(listOf("a", "b", "c"))
        val events = mutableListOf<GeminiRoutingEvent?>()
        val router = GeminiDubRouter(false, update = { events += it }, pause = { error("A daily limit must not wait") }, pool = pool)
        val keys = mutableListOf<Int>()
        suspend fun send() = router.runKeyed(GeminiTask.SPEECH) { model, key ->
            keys += key
            if (key == 0) throw limit(model, daily)
            "key $key"
        }
        assertEquals("key 1", send())
        assertEquals("key 1", send())
        assertEquals(listOf(0, 1, 1), keys)
        assertEquals(listOf(GeminiRoutingEvent.KeySwitched(GeminiTask.SPEECH, 0, 1, 3)), events)
        // Only that task is parked on that key.
        assertFalse(pool.isAvailable(0, GeminiTask.SPEECH))
        assertTrue(pool.isAvailable(0, GeminiTask.SCENE))
    }

    @Test fun whenEveryKeyIsExhaustedTheLimitReachesTheCallerAndLaterRequestsFailFast() = runBlocking<Unit> {
        val pool = GeminiKeyPool(listOf("a", "b", "c"))
        val router = GeminiDubRouter(false, pause = { error("No waiting for a daily limit") }, pool = pool)
        val keys = mutableListOf<Int>()
        val failure = runCatching {
            router.runKeyed(GeminiTask.SPEECH) { model, key -> keys += key; throw limit(model, daily, 15) }
        }.exceptionOrNull() as GeminiHttpFailure
        assertEquals(listOf(0, 1, 2), keys)
        assertEquals(DubIssue.GEMINI_LIMIT, failure.issue)
        assertEquals(15, failure.line)
        var again = 0
        val next = runCatching { router.runKeyed(GeminiTask.SPEECH) { _, _ -> again++ } }.exceptionOrNull() as GeminiHttpFailure
        assertEquals(0, again)
        assertEquals(DubIssue.GEMINI_LIMIT, next.issue)
    }

    @Test fun aKeyThatKeepsHittingThePerMinuteLimitIsRetriedAFewTimesThenRotated() = runBlocking<Unit> {
        val clock = Clock()
        val waits = mutableListOf<Long>()
        val router = GeminiDubRouter(false, pause = { waits += it; clock.now += it }, clock = { clock.now },
            pool = GeminiKeyPool(listOf("a", "b")))
        val keys = mutableListOf<Int>()
        val result = router.runKeyed(GeminiTask.SPEECH) { model, key ->
            keys += key
            if (key == 0) throw limit(model, perMinute)
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(listOf(0, 0, 0, 0, 0, 1), keys)
        assertEquals(listOf(60_250L, 90_375L, 120_000L, 120_000L), waits)
    }

    @Test fun aRejectedKeyIsSkippedOnlyWhenAnotherKeyIsLeft() = runBlocking<Unit> {
        val router = GeminiDubRouter(false, pool = GeminiKeyPool(listOf("a", "b")))
        val keys = mutableListOf<Int>()
        val result = router.runKeyed(GeminiTask.SPEECH) { model, key ->
            keys += key
            if (key == 0) throw GeminiHttpFailure(DubIssue.GEMINI_KEY_REJECTED, null, model, 401)
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(listOf(0, 1), keys)
        val last = GeminiHttpFailure(DubIssue.GEMINI_KEY_REJECTED, null, GeminiDubModel.SPEAK, 401)
        val single = runCatching { GeminiDubRouter(false).run(GeminiTask.SPEECH) { throw last } }.exceptionOrNull()
        assertSame(last, single)
    }

    @Test fun modelFallbackIsTriedOnAKeyBeforeMovingToTheNextKey() = runBlocking<Unit> {
        val router = GeminiDubRouter(true, pause = { error("no wait") }, pool = GeminiKeyPool(listOf("a", "b")))
        val seen = mutableListOf<Pair<Int, GeminiDubModel>>()
        val result = router.runKeyed(GeminiTask.SPEECH) { model, key ->
            seen += key to model
            if (key == 0) throw limit(model, daily)
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(listOf(0 to GeminiDubModel.SPEAK, 0 to GeminiDubModel.SPEAK_LITE, 1 to GeminiDubModel.SPEAK), seen)
    }

    @Test fun parkedKeysSurviveARestartAndFreeThemselvesAtThePacificMidnight() {
        var wall = 1_700_000_000_000L
        val saved = mutableListOf<Map<String, Long>>()
        val pool = GeminiKeyPool(listOf("a", "b"), wallClock = { wall }, persist = { saved += it })
        val reset = nextGeminiDailyReset(wall)
        assertTrue(reset > wall && reset - wall <= 25 * 3_600_000L)
        pool.park(0, GeminiTask.SPEECH, reset)
        assertEquals(1, pool.pick(GeminiTask.SPEECH, 0))
        val restarted = GeminiKeyPool(listOf("a", "b"), saved.last(), wallClock = { wall })
        assertFalse(restarted.isAvailable(0, GeminiTask.SPEECH))
        assertNotNull(restarted.soonestRetryMs(GeminiTask.SPEECH))
        wall = reset + 1
        assertTrue(restarted.isAvailable(0, GeminiTask.SPEECH))
        assertEquals(0, restarted.pick(GeminiTask.SPEECH, 0))
    }
}
