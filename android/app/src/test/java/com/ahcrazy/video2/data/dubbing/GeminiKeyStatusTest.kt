package com.ahcrazy.video2.data.dubbing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class GeminiKeyStatusTest {
    private val utc = ZoneId.of("UTC")

    @Test fun freeKeyIsWorking() {
        assertEquals("شغال · مفيش موديل واقف", keyStatusLine(emptyList(), 1_000L, utc))
        assertEquals("شغال · مفيش موديل واقف", keyStatusLine(listOf(KeyRest("m", 500L, "daily")), 1_000L, utc))
    }

    @Test fun restingModelsShowTimeAndReason() {
        val line = keyStatusLine(listOf(KeyRest("a", 8 * 3_600_000L, "daily"), KeyRest("b", 8 * 3_600_000L, "daily"),
            KeyRest("c", 9 * 3_600_000L, "404")), 0L, utc)
        assertTrue(line, line.contains("a، b واقف لحد 08:00"))
        assertTrue(line, line.contains("c واقف لحد 09:00، السبب: جوجل مش لاقي الموديل (404)"))
    }
}
