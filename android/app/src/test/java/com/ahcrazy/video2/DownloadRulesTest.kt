package com.ahcrazy.video2

import com.ahcrazy.video2.data.DeviceState
import com.ahcrazy.video2.data.JobPlan
import com.ahcrazy.video2.data.RuleSet
import com.ahcrazy.video2.data.WaitReason
import com.ahcrazy.video2.data.linksIn
import com.ahcrazy.video2.data.nextOccurrenceOfHour
import com.ahcrazy.video2.data.waitReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class DownloadRulesTest {
    private val now = 1_700_000_000_000L
    private fun device(wifi: Boolean = true, battery: Int = 80, charging: Boolean = false) = DeviceState(wifi, battery, charging, now)

    @Test fun noRulesMeansGo() {
        assertNull(waitReason(RuleSet(), JobPlan(), device(wifi = false, battery = 3)))
    }

    @Test fun wifiOnlyWaitsOnMobileData() {
        assertEquals(WaitReason.WIFI, waitReason(RuleSet(wifiOnly = true), JobPlan(), device(wifi = false)))
        assertNull(waitReason(RuleSet(wifiOnly = true), JobPlan(), device(wifi = true)))
    }

    @Test fun lowBatteryWaitsUnlessCharging() {
        val rules = RuleSet(minBatteryPercent = 20)
        assertEquals(WaitReason.BATTERY, waitReason(rules, JobPlan(), device(battery = 10)))
        assertNull(waitReason(rules, JobPlan(), device(battery = 10, charging = true)))
        assertNull(waitReason(rules, JobPlan(), device(battery = 50)))
    }

    @Test fun scheduledJobWaitsForItsTimeThenForTheCharger() {
        val plan = JobPlan(startAtMs = now + 60_000, needsCharging = true)
        assertEquals(WaitReason.SCHEDULE, waitReason(RuleSet(), plan, device(charging = true)))
        val later = JobPlan(startAtMs = now - 1, needsCharging = true)
        assertEquals(WaitReason.CHARGING, waitReason(RuleSet(), later, device(charging = false)))
        assertNull(waitReason(RuleSet(), later, device(charging = true)))
    }

    @Test fun nextHourIsInTheFutureAndWithinADay() {
        val next = nextOccurrenceOfHour(2, now)
        assertTrue(next > now && next - now <= 24 * 3_600_000L + 3_600_000L)
        val c = Calendar.getInstance().apply { timeInMillis = next }
        assertEquals(2, c.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, c.get(Calendar.MINUTE))
    }

    @Test fun findsEachLinkOnce() {
        val text = "https://youtu.be/dQw4w9WgXcQ\nكلام\nhttps://example.org/a.mp4, https://youtu.be/dQw4w9WgXcQ"
        assertEquals(listOf("https://youtu.be/dQw4w9WgXcQ", "https://example.org/a.mp4"), linksIn(text))
    }
}
