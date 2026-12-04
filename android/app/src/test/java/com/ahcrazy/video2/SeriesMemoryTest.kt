package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.SeriesKey
import com.ahcrazy.video2.core.util.SeriesMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeriesMemoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun episodesOfOneSeriesShareAKey() {
        assertEquals(SeriesKey.of("Money Heist S01E02 1080p"), SeriesKey.of("Money Heist S02E10 720p"))
        assertEquals(SeriesKey.of("مسلسل الاختيار الحلقة 5"), SeriesKey.of("مسلسل الاختيار الحلقة 12"))
        assertNotEquals(SeriesKey.of("Money Heist S01E02"), SeriesKey.of("Dark S01E02"))
        assertNull(SeriesKey.of("12"))
    }

    @Test fun laterEpisodesSeeEarlierNotes() {
        val memory = SeriesMemory(temp.newFolder("series"))
        assertEquals("only this", memory.withMemory("Show E01", "only this"))
        memory.remember("Show E01", "Professor = البروفيسور\nBerlin = برلين")
        val next = memory.withMemory("Show E02", "Tokyo = طوكيو")
        assertTrue(next, next.contains("Professor = البروفيسور") && next.endsWith("Tokyo = طوكيو"))
        memory.remember("Show E02", "Tokyo = طوكيو")
        assertTrue(memory.recall("Show E03").lines().containsAll(listOf("Berlin = برلين", "Tokyo = طوكيو")))
    }
}
