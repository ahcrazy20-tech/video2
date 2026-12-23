package com.ahcrazy.video2

import com.ahcrazy.video2.data.GeminiAttempt
import com.ahcrazy.video2.data.GeminiTranslateRouter
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.data.dubbing.nextGeminiDailyReset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Nine keys, three models, simulated Google replies: the strongest model is used on every key before a weaker one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiRotationSimTest {
    private var now = 1_800_000_000_000L
    private val waits = mutableListOf<Long>()
    private val models = listOf("strong", "mid", "weak")

    private fun quotaBody(id: String) =
        """{"error":{"code":429,"details":[{"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[{"quotaId":"$id","quotaValue":"20"}]}]}}"""
    private val perMinute get() = GeminiAttempt.Error(429, quotaBody("GenerateRequestsPerMinutePerProjectPerModel-FreeTier"))
    private val perDay get() = GeminiAttempt.Error(429, quotaBody("GenerateRequestsPerDayPerProjectPerModel-FreeTier"))

    private fun router(send: (String, String) -> GeminiAttempt) = GeminiTranslateRouter(
        secrets = (1..9).map { "s$it" }, models = models,
        pool = GeminiKeyPool((1..9).map { "k$it" }, wallClock = { now }),
        paceMs = 0, wallClock = { now }, ledger = { null }, sleep = { waits += it; now += it }, spread = true,
        send = { secret, model, _, _ -> send(secret, model) })

    @Test fun theStrongestModelIsUsedOnEveryKeyBeforeAWeakerOne() {
        val used = mutableListOf<String>()
        val r = router { k, m -> used += "$k/$m"; GeminiAttempt.Text("ok") }
        repeat(18) { assertEquals("strong", r.run("s", "u").model) }
        assertEquals("all nine keys share the load", 9, used.map { it.substringBefore('/') }.distinct().size)
        assertTrue(used.all { it.endsWith("/strong") })
    }

    @Test fun oneKeyHittingItsDailyLimitOnTheStrongestModelDoesNotRestTheOthers() {
        val used = mutableListOf<String>()
        val r = router { k, m -> used += "$k/$m"; if (k == "s1" && m == "strong") perDay else GeminiAttempt.Text("ok") }
        repeat(20) { assertEquals("strong", r.run("s", "u").model) }
        assertEquals("the spent lane is asked once", 1, used.count { it == "s1/strong" })
        assertTrue(used.none { it.endsWith("/mid") || it.endsWith("/weak") })
    }

    @Test fun whenEveryKeyIsSpentOnTheStrongestModelTheNextOneTakesOverAndTheResetBringsTheStrongestBack() {
        var spent = true
        val r = router { _, m -> if (m == "strong" && spent) perDay else GeminiAttempt.Text("ok") }
        repeat(3) { assertEquals("mid", r.run("s", "u").model) }
        spent = false
        assertEquals("still resting before the reset", "mid", r.run("s", "u").model)
        now = nextGeminiDailyReset(now) + 1_000L
        assertEquals("strong", r.run("s", "u").model)
    }

    @Test fun aPerMinuteLimitOnOneLaneMovesToAnotherKeyWithoutWaiting() {
        var first = true
        val r = router { _, m -> if (first && m == "strong") { first = false; perMinute } else GeminiAttempt.Text("ok") }
        assertEquals("strong", r.run("s", "u").model)
        assertTrue("no wait: another key had the strongest model ready", waits.isEmpty())
    }

    @Test fun aGoneModelIsDroppedForAllKeysAndATransientErrorRotatesOn() {
        val used = mutableListOf<String>()
        var flaky = 0
        val r = router { k, m ->
            used += "$k/$m"
            when {
                m == "strong" -> GeminiAttempt.Error(404, "This model is no longer available to new users")
                m == "mid" && flaky++ == 0 -> GeminiAttempt.Error(503, "overloaded")
                else -> GeminiAttempt.Text("ok")
            }
        }
        repeat(5) { assertEquals("mid", r.run("s", "u").model) }
        assertEquals("404 is asked once for the whole account", 1, used.count { it.endsWith("/strong") })
    }

    @Test fun aProjectWideLimitRestsOnlyThatKey() {
        val body = """{"error":{"code":429,"message":"billing","details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"BILLING_DISABLED"}]}}"""
        val used = mutableListOf<String>()
        val r = router { k, m -> used += "$k/$m"; if (k == "s1") GeminiAttempt.Error(429, body) else GeminiAttempt.Text("ok") }
        repeat(12) { assertEquals("strong", r.run("s", "u").model) }
        assertEquals("the broken key is asked once, never again today", 1, used.count { it.startsWith("s1/") })
    }
}
