package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.SkipRanges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SkipRangesTest {
    @Test fun roundTripsAndIgnoresJunk() {
        val ranges = SkipRanges.add(emptyList(), 10_000, 40_000)
        assertEquals(ranges, SkipRanges.parse(SkipRanges.format(ranges)))
        assertEquals(emptyList<LongRange>(), SkipRanges.parse("abc,5-6,9-"))
    }

    @Test fun tooShortPartsAreNotSaved() = assertEquals(emptyList<LongRange>(), SkipRanges.add(emptyList(), 0, 1_000))

    @Test fun overlappingPartReplacesTheOldOne() {
        val first = SkipRanges.add(emptyList(), 10_000, 40_000)
        assertEquals(listOf(12_000L..50_000L), SkipRanges.add(first, 12_000, 50_000))
    }

    @Test fun activeOnlyInsideThePart() {
        val r = listOf(10_000L..40_000L)
        assertNull(SkipRanges.activeAt(r, 5_000))
        assertEquals(10_000L..40_000L, SkipRanges.activeAt(r, 20_000))
        assertNull(SkipRanges.activeAt(r, 40_000))
    }
}
