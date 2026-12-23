package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.UsageLedger
import com.ahcrazy.video2.core.net.UsageOutcome
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.data.GeminiAttempt
import com.ahcrazy.video2.data.GeminiExhaustedException
import com.ahcrazy.video2.data.GeminiTranslateRouter
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UsageLedgerTest {
    private var now = 1_800_000_000_000L
    private fun ledger() = UsageLedger(null) { now }

    @Test fun countsPerStageKeyAndModelAndRollsOverAtTheNextPacificDay() {
        val l = ledger()
        l.record(UsageStage.TRANSLATE, "gemini", "m", UsageOutcome.OK)
        l.record(UsageStage.TRANSLATE, "gemini", "m", UsageOutcome.LIMITED)
        l.record(UsageStage.TTS, "gemini2", "t", UsageOutcome.OK)
        assertEquals(2, l.stageTotal(UsageStage.TRANSLATE))
        assertEquals(1, l.laneCount(UsageStage.TTS, "gemini2", "t"))
        now += 30 * 3_600_000L
        assertEquals(0, l.stageTotal(UsageStage.TRANSLATE))
    }

    @Test fun aParkedModelIsSharedWithKeysOfTheSameProjectAndExpires() {
        val l = ledger()
        l.peers = { if (it == "gemini" || it == "gemini2") listOf("gemini", "gemini2") else listOf(it) }
        l.parkModel("gemini", "big", now + 60_000)
        assertTrue(l.isModelParked("gemini2", "big"))
        assertFalse(l.isModelParked("gemini3", "big"))
        assertFalse(l.isModelParked("gemini", "lite"))
        now += 61_000
        assertFalse(l.isModelParked("gemini2", "big"))
    }

    @Test fun limitsAreReadBackAndZeroMeansNone() {
        val l = ledger()
        assertFalse(l.stageAtLimit(UsageStage.REVIEW))
        l.setStageLimit(UsageStage.REVIEW, 2)
        l.record(UsageStage.REVIEW, "gemini", "m", UsageOutcome.OK)
        assertFalse(l.stageAtLimit(UsageStage.REVIEW))
        l.record(UsageStage.REVIEW, "gemini", "m", UsageOutcome.OK)
        assertTrue(l.stageAtLimit(UsageStage.REVIEW))
    }

    private fun router(l: UsageLedger, keys: Int, stage: UsageStage, used: MutableList<String>) = GeminiTranslateRouter(
        secrets = (1..keys).map { "secret$it" }, models = listOf("big", "lite"),
        pool = GeminiKeyPool((1..keys).map { if (it == 1) "gemini" else "gemini$it" }, wallClock = { now }),
        paceMs = 0, wallClock = { now }, sleep = { now += it }, stage = stage, ledger = { l },
        send = { secret, model, _, _ -> used += "$secret/$model"; GeminiAttempt.Text("ok") })

    @Test fun aStageLimitStopsGeminiForThatStageOnly() {
        val l = ledger(); val used = mutableListOf<String>()
        l.setStageLimit(UsageStage.TRANSLATE, 2)
        val r = router(l, 1, UsageStage.TRANSLATE, used)
        r.run("s", "u"); r.run("s", "u")
        try { r.run("s", "u"); fail("limit not enforced") } catch (_: GeminiExhaustedException) {}
        assertEquals(2, used.size)
        router(l, 1, UsageStage.REVIEW, used).run("s", "u")
        assertEquals(3, used.size)
    }

    @Test fun aPerKeyModelLimitMovesToTheNextModelThenTheNextKey() {
        val l = ledger(); val used = mutableListOf<String>()
        l.setLaneLimit(UsageStage.TRANSLATE, 1)
        val r = router(l, 2, UsageStage.TRANSLATE, used)
        repeat(4) { r.run("s", "u") }
        // Strongest model on every key first, then the weaker one on every key.
        assertEquals(setOf("secret1/big", "secret2/big"), used.take(2).toSet())
        assertEquals(setOf("secret1/lite", "secret2/lite"), used.drop(2).toSet())
        assertEquals(4, used.size)
    }

    @Test fun aModelSpentInAnotherStageIsSkippedHere() {
        val l = ledger(); val used = mutableListOf<String>()
        l.parkModel("gemini", "big", now + 3_600_000)
        router(l, 1, UsageStage.TRANSCRIBE, used).run("s", "u")
        assertEquals(listOf("secret1/lite"), used)
    }
}
