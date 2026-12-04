package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DubToneJudgeTest {
    @Test fun hardestTonesComeFirstAndNeutralLinesAreNeverJudged() {
        val styles = mapOf(0 to "", 1 to "cheerful and smiling", 2 to "whispered", 3 to "tense and angry", 4 to "whispered")
        val lengths = mapOf(0 to 10, 1 to 50, 2 to 20, 3 to 5, 4 to 40)
        assertEquals(listOf(4, 2, 3), DubReview.toneCandidates(styles, { lengths.getValue(it) }, 3))
        assertTrue(DubReview.toneCandidates(styles, { 1 }, 0).isEmpty())
    }

    @Test fun onlyClearlyBadScoresTriggerARedo() {
        assertTrue(DubReview.toneNeedsRedo(1)); assertTrue(DubReview.toneNeedsRedo(2))
        assertFalse(DubReview.toneNeedsRedo(3)); assertFalse(DubReview.toneNeedsRedo(null))
    }
}

class MapOrderedTest {
    @org.junit.Test fun keepsInputOrderWhateverTheFinishOrder() = kotlinx.coroutines.runBlocking {
        val out = com.ahcrazy.video2.data.dubbing.mapOrdered((1..6).toList(), 3) { n ->
            kotlinx.coroutines.delay((7 - n) * 5L); n * 10
        }
        org.junit.Assert.assertEquals(listOf(10, 20, 30, 40, 50, 60), out)
    }
    @org.junit.Test fun singleWorkerRunsOneByOne() = kotlinx.coroutines.runBlocking {
        val seen = mutableListOf<Int>()
        com.ahcrazy.video2.data.dubbing.mapOrdered(listOf(1, 2, 3), 1) { seen += it }
        org.junit.Assert.assertEquals(listOf(1, 2, 3), seen)
    }
}
