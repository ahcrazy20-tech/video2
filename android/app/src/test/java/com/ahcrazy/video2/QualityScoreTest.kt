package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.QualityScore
import org.junit.Assert.*
import org.junit.Test

class QualityScoreTest {
    private fun cue(i: Int, s: Double, e: Double, o: String, t: String) = SubCue(i, s, e, o, t)
    private val good = (0 until 10).map { cue(it, it * 3.0, it * 3.0 + 2.5, "Hello there friend number $it", "أهلا يا صديقي رقم $it") }

    @Test fun cleanTrackScoresFull() {
        val r = QualityScore.assess(good, "ar")
        assertEquals(100, r.overall); assertTrue(r.worst.isEmpty())
    }

    @Test fun untranslatedAndBlankLinesLowerTranslationScore() {
        val cues = good.toMutableList()
        cues[2] = cues[2].copy(translated = cues[2].original)
        cues[5] = cues[5].copy(translated = "")
        val r = QualityScore.assess(cues, "ar")
        assertEquals(60, r.translation); assertEquals(setOf(2, 5), r.worst.toSet()); assertTrue(r.overall < 100)
    }

    @Test fun transcriptionLoopIsFlagged() {
        val cues = good.mapIndexed { i, c -> if (i in 3..6) c.copy(original = "Thank you.") else c }
        assertTrue(QualityScore.assess(cues, "ar").transcription < 100)
    }

    @Test fun overlapAndUnreadableSpeedHurtTiming() {
        val cues = good.toMutableList()
        cues[4] = cue(4, 12.0, 12.5, "x", "نص طويل جدا جدا جدا لا يمكن قراءته في نصف ثانية")
        cues[7] = cues[7].copy(startSec = cues[6].endSec - 1.0)
        assertEquals(60, QualityScore.assess(cues, "ar").timing)
    }

    @Test fun emptyTrackScoresZero() = assertEquals(0, QualityScore.assess(emptyList(), "ar").overall)
}
