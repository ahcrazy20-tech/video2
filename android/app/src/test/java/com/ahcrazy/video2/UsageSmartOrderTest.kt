package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.UsageLedger
import com.ahcrazy.video2.core.net.UsageOutcome
import com.ahcrazy.video2.core.net.UsageStage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageSmartOrderTest {
    @Test fun aModelThatKeepsFailingIsMarkedAndOthersAreNot() {
        val ledger = UsageLedger(null)
        repeat(4) { ledger.record(UsageStage.TRANSCRIBE, "gemini", "bad-model", UsageOutcome.ERROR) }
        repeat(4) { ledger.record(UsageStage.TRANSCRIBE, "gemini", "good-model", UsageOutcome.OK) }
        ledger.record(UsageStage.TRANSCRIBE, "gemini", "new-model", UsageOutcome.ERROR)
        assertTrue(ledger.modelFailing(UsageStage.TRANSCRIBE, "bad-model"))
        assertFalse(ledger.modelFailing(UsageStage.TRANSCRIBE, "good-model"))
        assertFalse("too little data to judge", ledger.modelFailing(UsageStage.TRANSCRIBE, "new-model"))
        assertFalse("other stages are separate", ledger.modelFailing(UsageStage.TRANSLATE, "bad-model"))
    }

    @Test fun todaysRequestsAreSummedForTheDailyList() {
        val ledger = UsageLedger(null)
        ledger.record(UsageStage.TRANSLATE, "gemini", "m", UsageOutcome.OK)
        ledger.record(UsageStage.TTS, "gemini2", "m", UsageOutcome.LIMITED)
        assertTrue(ledger.dailyTotals().last().second == 2)
    }
}
