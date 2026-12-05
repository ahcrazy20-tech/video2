package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.UsageReport
import com.ahcrazy.video2.core.net.UsageRow
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.data.UsageReportScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageReportTest {
    @Test fun nothingSpentMeansNoReport() = assertNull(UsageReport.build(emptyList(), emptyList(), listOf("gemini"), 0L, true))

    @Test fun reportListsEachKeyAndCountsKeysStillWithQuota() {
        val rows = listOf(UsageRow(UsageStage.TTS, "gemini", "m", 8, 2, 0), UsageRow(UsageStage.TRANSLATE, "gemini2", "m", 5, 0, 0),
            UsageRow(UsageStage.TTS, "gemini2", "m", 3, 0, 0))
        val (title, body) = UsageReport.build(rows, listOf(Triple("gemini", "m", 1_000L)), listOf("gemini", "gemini2", "gemini3"), 500L, true)!!
        assertTrue(title.contains("18"))
        assertTrue(body.contains("مفتاح 1: 10 (2 اتحدّد)"))
        assertTrue(body.contains("مفتاح 2: 8"))
        assertTrue(body.endsWith("2 من 3"))
    }

    @Test fun nextTriggerIsTodayEveningOrTomorrow() {
        val cal = java.util.Calendar.getInstance().apply { set(2026, 11, 5, 9, 0, 0) }
        val t = java.util.Calendar.getInstance().apply { timeInMillis = UsageReportScheduler.nextTrigger(cal.timeInMillis) }
        assertEquals(20, t.get(java.util.Calendar.HOUR_OF_DAY)); assertEquals(5, t.get(java.util.Calendar.DAY_OF_MONTH))
        cal.set(java.util.Calendar.HOUR_OF_DAY, 21)
        val u = java.util.Calendar.getInstance().apply { timeInMillis = UsageReportScheduler.nextTrigger(cal.timeInMillis) }
        assertEquals(6, u.get(java.util.Calendar.DAY_OF_MONTH))
    }
}
