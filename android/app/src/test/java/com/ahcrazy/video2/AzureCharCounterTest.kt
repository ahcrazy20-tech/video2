package com.ahcrazy.video2

import com.ahcrazy.video2.data.dubbing.AzureCharCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AzureCharCounterTest {
    @Test fun countsInTheMonthAndStartsOverNextMonth() {
        var now = 1_764_000_000_000L // late November 2025
        val counter = AzureCharCounter(null) { now }
        counter.add(479_999)
        assertFalse(counter.exhausted())
        counter.add(1)
        assertTrue(counter.exhausted())
        now += 40L * 24 * 3600 * 1000
        assertEquals(0L, counter.used())
        assertFalse(counter.exhausted())
    }
}
