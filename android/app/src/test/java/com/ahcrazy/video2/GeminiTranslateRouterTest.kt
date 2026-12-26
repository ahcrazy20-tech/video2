package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.ModelBench
import com.ahcrazy.video2.data.GeminiAttempt
import com.ahcrazy.video2.data.GeminiExhaustedException
import com.ahcrazy.video2.data.GeminiTranslateEvent
import com.ahcrazy.video2.data.GeminiTranslateRouter
import com.ahcrazy.video2.data.GeminiRefusedException
import com.ahcrazy.video2.data.GeminiUnavailableException
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.data.geminiStatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Quota bodies are parsed with Android's org.json.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiTranslateRouterTest {
    private var now = 1_800_000_000_000L
    private val waits = mutableListOf<Long>()
    private val events = mutableListOf<GeminiTranslateEvent>()
    private val persisted = mutableListOf<Map<String, Long>>()

    private fun quotaBody(id: String, value: Int) =
        """{"error":{"code":429,"details":[{"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[{"quotaId":"$id","quotaValue":"$value"}]}]}}"""
    private val perMinute get() = GeminiAttempt.Error(429, quotaBody("GenerateRequestsPerMinutePerProjectPerModel-FreeTier", 10))
    private val perDay get() = GeminiAttempt.Error(429, quotaBody("GenerateRequestsPerDayPerProjectPerModel-FreeTier", 20))

    private fun router(keys: Int, models: List<String> = listOf("big", "lite"), bench: ModelBench = ModelBench { now },
                       send: (String, String) -> GeminiAttempt) =
        GeminiTranslateRouter(
            secrets = (1..keys).map { "secret$it" }, models = models,
            pool = GeminiKeyPool((1..keys).map { "k$it" }, wallClock = { now }, persist = { persisted += it }),
            paceMs = 0, wallClock = { now }, sleep = { waits += it; now += it }, onEvent = { events += it }, bench = bench,
            send = { secret, model, _, _ -> send(secret, model) })

    @Test fun perMinuteLimitWaitsAboutAMinuteAndResumesTheSameRequestOnASingleKey() {
        var calls = 0
        val r = router(1, listOf("big")) { _, _ -> if (++calls == 1) perMinute else GeminiAttempt.Text("done") }
        val reply = r.run("sys", "user")
        assertEquals("done", reply.text)
        assertEquals(2, calls)
        assertTrue("waited ${waits.sum()} ms", waits.sum() in 55_000L..90_000L)
        assertTrue(events.any { it is GeminiTranslateEvent.Waiting && it.seconds in 30..90 })
    }

    @Test fun aBareExhaustedMessageKeepsFailingModelBehindThatModelInsteadOfRetryingItEveryMinute() {
        val used = mutableListOf<String>()
        val bare = GeminiAttempt.Error(429, """{"error":{"code":429,"message":"Resource has been exhausted (e.g. check quota).","status":"RESOURCE_EXHAUSTED"}}""")
        val r = router(1, listOf("big", "lite")) { _, model -> used += model; if (model == "big") bare else GeminiAttempt.Text("ok") }
        repeat(4) { now += 200_000L; assertEquals("ok", r.run("s", "u").text) }
        assertEquals(List(4) { listOf("big", "lite") }.flatten(), used)
        used.clear()
        now += 200_000L
        assertEquals("ok", r.run("s", "u").text)
        assertEquals("the spent model is no longer asked", listOf("lite"), used)
    }

    @Test fun aModelGoogleNoLongerOffersIsDroppedForEveryKeyAfterOneRequest() {
        val used = mutableListOf<String>()
        val gone = GeminiAttempt.Error(404, "This model is no longer available to new users")
        val r = router(3, listOf("old", "new")) { secret, model -> used += "$secret/$model"; if (model == "old") gone else GeminiAttempt.Text("ok") }
        repeat(3) { assertEquals("ok", r.run("s", "u").text) }
        assertEquals("the retired model is asked once, not once per key", 1, used.count { it.endsWith("/old") })
    }

    @Test fun aDailyLimitMovesToTheNextKeyWithoutWaitingAndIsRemembered() {
        val used = mutableListOf<String>()
        val r = router(2, listOf("big")) { secret, _ -> used += secret; if (secret == "secret1") perDay else GeminiAttempt.Text("ok") }
        assertEquals("ok", r.run("s", "u").text)
        assertEquals(listOf("secret1", "secret2"), used)
        assertTrue(waits.isEmpty())
        assertTrue(persisted.isNotEmpty())
        // The next batch goes straight to the key that still works.
        used.clear()
        r.run("s", "u")
        assertEquals(listOf("secret2"), used)
    }

    @Test fun aPerMinuteLimitOnOneKeyRotatesToAnotherKeyInsteadOfSleeping() {
        val r = router(2, listOf("big")) { secret, _ -> if (secret == "secret1") perMinute else GeminiAttempt.Text("ok") }
        assertEquals("ok", r.run("s", "u").text)
        assertTrue(waits.isEmpty())
        assertTrue(events.any { it is GeminiTranslateEvent.Rotated && it.key == 2 })
    }

    @Test fun aModelThatKeepsFailingOneRequestIsLeftForTheNextModelInsteadOfCyclingKeys() {
        val used = mutableListOf<String>()
        val r = router(5, listOf("big", "lite")) { _, model -> used += model; if (model == "big") GeminiAttempt.Error(0, "finish=MAX_TOKENS") else GeminiAttempt.Text("ok") }
        assertEquals("lite", r.runWith(maxFailuresPerModel = 2) { secret, model -> used += model; if (model == "big") GeminiAttempt.Error(0, "x") else GeminiAttempt.Text("ok") }.model)
        assertTrue(used.count { it == "big" } <= 2)
        assertTrue(events.any { it is GeminiTranslateEvent.Failed && it.model == "big" })
    }

    @Test fun overloadedServerBacksOffThenSucceeds() {
        var calls = 0
        val r = router(1, listOf("big")) { _, _ -> if (++calls <= 2) GeminiAttempt.Error(503, "overloaded") else GeminiAttempt.Text("ok") }
        assertEquals("ok", r.run("s", "u").text)
        assertEquals(3, calls)
        assertTrue(waits.sum() >= 4_000L + 8_000L - 2_000L)
        assertTrue(events.any { it is GeminiTranslateEvent.Waiting && it.busy })
    }

    @Test fun networkDropsAndServerErrorsAreRetried() {
        val seq = ArrayDeque(listOf(GeminiAttempt.Error(0, "timeout"), GeminiAttempt.Error(500), GeminiAttempt.Text("ok")))
        val r = router(1, listOf("big")) { _, _ -> seq.removeFirst() }
        assertEquals("ok", r.run("s", "u").text)
    }

    @Test fun everyKeyAndModelOutOfDailyQuotaRaisesExhaustedSoGroqMayTakeOver() {
        val r = router(2) { _, _ -> perDay }
        try { r.run("s", "u"); fail("expected exhaustion") } catch (e: GeminiExhaustedException) { assertTrue(e.retryInMs!! > 0) }
        assertTrue(events.contains(GeminiTranslateEvent.Exhausted))
    }

    @Test fun aRejectedKeyIsSkippedAndTheNextOneUsed() {
        val r = router(2, listOf("big")) { secret, _ -> if (secret == "secret1") GeminiAttempt.Error(400, "API key not valid") else GeminiAttempt.Text("ok") }
        assertEquals("ok", r.run("s", "u").text)
    }

    @Test fun aModelThatRefusesTheRequestIsSkippedInsteadOfEndingGemini() {
        val r = router(1) { _, model -> if (model == "big") GeminiAttempt.Error(400, "bad request") else GeminiAttempt.Text(model) }
        assertEquals("lite", r.run("s", "u").text)
    }

    @Test fun theLiteModelTakesOverWhenTheBigOneIsOutOfDailyQuota() {
        val r = router(1) { _, model -> if (model == "big") perDay else GeminiAttempt.Text(model) }
        assertEquals("lite", r.run("s", "u").text)
    }

    @Test fun persistentOverloadEventuallyStopsWithoutFallingBackToAnotherProvider() {
        val r = router(1, listOf("big")) { _, _ -> GeminiAttempt.Error(503) }
        try { r.run("s", "u"); fail("expected unavailable") } catch (e: GeminiUnavailableException) { assertFalse(waits.isEmpty()) }
    }

    private fun patientRouter(keys: Int = 1, models: List<String> = listOf("big"), calls: MutableList<String>? = null,
                              send: (String, String) -> GeminiAttempt) =
        GeminiTranslateRouter(
            secrets = (1..keys).map { "secret$it" }, models = models,
            pool = GeminiKeyPool((1..keys).map { "k$it" }, wallClock = { now }, persist = { persisted += it }),
            paceMs = 0, wallClock = { now }, sleep = { waits += it; now += it }, onEvent = { events += it }, patient = true,
            send = { secret, model, _, _ -> calls?.add("$secret/$model"); send(secret, model) })

    private val overloaded = GeminiAttempt.Error(503, """{"error":{"message":"The model is overloaded. Please try again later."}}""")

    // Fifteen keys, so every try finds a lane that is not resting: the only waits left are the ones patient mode adds.
    @Test fun patientModeWaitsBetweenTriesAfterThreeFailuresInARow() {
        var calls = 0
        val r = patientRouter(keys = 15) { _, _ -> if (++calls <= 5) overloaded else GeminiAttempt.Text("ok") }
        assertEquals("ok", r.run("s", "u").text)
        assertEquals(6, calls)
        // The 4th, 5th and 6th tries each came after a countdown of 5, 10 and 15 s.
        assertEquals(30_000L, waits.sum())
        assertTrue(events.any { it is GeminiTranslateEvent.Waiting && it.busy })
    }

    @Test fun patientModeGivesGoogleSixMinutesBeforeSayingItIsUnavailableAndNamesTheLastAnswer() {
        val r = patientRouter(keys = 15) { _, _ -> overloaded }
        val e = try { r.run("s", "u"); fail("expected unavailable"); return } catch (e: GeminiUnavailableException) { e }
        assertEquals(360_000L, waits.sum())
        assertTrue(e.message!!, e.message!!.contains("HTTP 503 The model is overloaded"))
        assertEquals("HTTP 503 The model is overloaded. Please try again later.", e.detail)
    }

    @Test fun aRouterThatIsNotPatientUsesItsFifteenTriesAtOnce() {
        val r = GeminiTranslateRouter(
            secrets = (1..15).map { "secret$it" }, models = listOf("big"),
            pool = GeminiKeyPool((1..15).map { "k$it" }, wallClock = { now }), paceMs = 0,
            wallClock = { now }, sleep = { waits += it; now += it }, send = { _, _, _, _ -> overloaded })
        try { r.run("s", "u"); fail("expected unavailable") } catch (e: GeminiUnavailableException) { assertEquals(0L, waits.sum()) }
    }

    @Test fun onceOneRequestGaveUpTheOthersOfTheSameJobDoNotSpendMinutesOnGeminiToo() {
        val sent = mutableListOf<String>()
        val r = patientRouter(keys = 15, calls = sent) { _, _ -> GeminiAttempt.Error(500, "boom") }
        runCatching { r.run("s", "u") }
        val before = sent.size
        val waitedBefore = waits.sum()
        try { r.run("s", "u"); fail("expected unavailable") } catch (e: GeminiUnavailableException) { assertEquals("HTTP 500 boom", e.detail) }
        assertEquals("no new request", before, sent.size)
        assertEquals("no new wait", waitedBefore, waits.sum())
        now += 6 * 60_000L // Google has had its rest: Gemini is asked again
        runCatching { r.run("s", "u") }
        assertTrue(sent.size > before)
    }

    // Build 536 log: one refused batch was sent 23 times over 7 models, benched six of them and stopped the whole job as "not answering".
    @Test fun aTextGoogleFilterRefusesIsAskedOnceAndBlamesNoModelOrKey() {
        val sent = mutableListOf<String>()
        val bench = com.ahcrazy.video2.core.net.ModelBench { now }
        val r = GeminiTranslateRouter(
            secrets = listOf("secret1", "secret2"), models = listOf("big", "lite"),
            pool = GeminiKeyPool(listOf("k1", "k2"), wallClock = { now }), paceMs = 0, wallClock = { now },
            sleep = { waits += it; now += it }, patient = true, bench = bench,
            send = { secret, model, _, user -> sent += "$secret/$model"
                if (user == "refused") GeminiAttempt.refused("PROHIBITED_CONTENT") else GeminiAttempt.Text("ok") })
        repeat(5) {
            val e = try { r.run("s", "refused"); fail("expected a refusal"); return } catch (e: GeminiRefusedException) { e }
            assertEquals("PROHIBITED_CONTENT", e.code)
        }
        assertEquals("one request each, no other model or key for the same text", 5, sent.size)
        assertEquals(0L, waits.sum())
        assertFalse(bench.isBenched("big"))
        // The next batch goes to the strongest model as if nothing had happened.
        assertEquals("big", r.run("s", "other").model)
    }

    @Test fun anUnavailableMessageWithNoReasonStaysTheOldOne() {
        assertEquals("جمناي مش بيرد دلوقتي — الترجمة محفوظة وتكمل من نفس المكان", GeminiUnavailableException().message)
    }

    // The failure of 26 Dec 2026: Google answered 503 on the first two models of the chain (gemini-3.8-flash and 3.5-flash-lite are
    // the ones its forum reports overloaded on the free tier); the router asked every key for the first, then five keys for the
    // second, used its 15 tries and gave up without ever asking the third.
    @Test fun twoOverloadedModelsAtTheFrontDoNotUseUpAllTheTriesBeforeTheThirdIsAsked() {
        val used = mutableListOf<String>()
        val r = router(10, listOf("3.8-flash", "3.5-lite", "3.6-flash")) { _, model ->
            used += model
            if (model == "3.6-flash") GeminiAttempt.Text("ok") else GeminiAttempt.Error(503, "The model is overloaded.")
        }
        assertEquals("3.6-flash", r.run("s", "u").model)
        assertEquals(3, used.count { it == "3.8-flash" })
        assertEquals(3, used.count { it == "3.5-lite" })
        used.clear()
        assertEquals("the next request goes straight to the model that works", "3.6-flash", r.run("s", "u").model)
        assertEquals(listOf("3.6-flash"), used)
    }

    @Test fun aBenchedModelIsStillUsedWhenNoOtherModelCanTakeTheRequest() {
        val bench = ModelBench { now }
        bench.bench("front", now + 600_000L)
        val used = mutableListOf<String>()
        val r = router(2, listOf("front", "good"), bench) { _, model ->
            used += model
            if (model == "good") GeminiAttempt.Error(404, "no longer available") else GeminiAttempt.Text("late")
        }
        val reply = r.run("s", "u")
        assertEquals("front", reply.model)
        assertEquals("the model that is not benched was asked first", "good", used.first())
        assertFalse("an answer takes the model off the bench", bench.isBenched("front"))
    }

    @Test fun theOtherModelIsWaitedForInsteadOfSpillingOntoABenchedOne() {
        val bench = ModelBench { now }
        bench.bench("front", now + 600_000L)
        val used = mutableListOf<String>()
        val r = router(1, listOf("front", "good"), bench) { _, model -> used += model; GeminiAttempt.Text(model) }
        repeat(3) { assertEquals("good", r.run("s", "u").text) }
        assertEquals(listOf("good", "good", "good"), used)
    }

    @Test fun aLimitOrARejectedKeyIsNoStrikeAgainstTheModel() {
        val bench = ModelBench { now }
        var calls = 0
        val r = router(4, listOf("big"), bench) { secret, _ ->
            when (++calls) { 1, 2 -> perMinute; 3 -> GeminiAttempt.Error(400, "API key not valid"); else -> GeminiAttempt.Text("ok") }
        }
        assertEquals("ok", r.run("s", "u").text)
        // three failures that are not about the model, then an answer: nothing on the bench
        assertFalse(bench.isBenched("big"))
        assertEquals(0, bench.minutesLeft("big"))
    }

    @Test fun statusLinesShowKeyModelCountdownAndProgress() {
        assertEquals("جمناي · مفتاح 2 من 3 · m · خلص 60 من 300 سطر", geminiStatusText(GeminiTranslateEvent.Using(2, 3, "m"), 60, 300))
        assertTrue(geminiStatusText(GeminiTranslateEvent.Waiting(42, 1, 2, "m", busy = false), 10, 30)!!.contains("42 ثانية"))
        assertTrue(geminiStatusText(GeminiTranslateEvent.Exhausted, 1, 2)!!.contains("Groq"))
    }

    @Test fun theFirstKeyTriesEveryModelBeforeTheNextKeyStarts() {
        val used = mutableListOf<String>()
        val r = router(2, listOf("big", "lite")) { secret, model -> used += "$secret/$model"; GeminiAttempt.Error(500, "x") }
        runCatching { r.runWith(maxFailuresPerModel = 1) { secret, model -> used += "$secret/$model"; GeminiAttempt.Error(500, "x") } }
        assertEquals(listOf("secret1/big", "secret1/lite"), used.take(2))
    }

    @Test fun spreadModeUsesTheKeysRoundRobinSoEveryProjectWearsEvenly() {
        val used = mutableListOf<String>()
        val r = GeminiTranslateRouter(
            secrets = listOf("s1", "s2", "s3"), models = listOf("big"),
            pool = GeminiKeyPool(listOf("k1", "k2", "k3"), wallClock = { now }),
            paceMs = 0, wallClock = { now }, sleep = { now += it }, spread = true,
            send = { secret, _, _, _ -> used += secret; GeminiAttempt.Text("ok") })
        repeat(6) { r.run("s", "u") }
        assertEquals(listOf("s1", "s2", "s3", "s1", "s2", "s3"), used)
    }
}
