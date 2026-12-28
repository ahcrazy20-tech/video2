package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.Disagreement
import com.ahcrazy.video2.core.util.TranscriptConsensus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptConsensusTest {
    private fun cue(i: Int, s: Double, e: Double, text: String, speaker: String = "") = SubCue(i, s, e, original = text, speaker = speaker)

    @Test fun spellingVariantsOfTheSameSentenceAreTheSame() {
        assertEquals(1.0, TranscriptConsensus.similarity("إزيك يا أحمد؟", "ازيك يا احمد"), 0.0001)
        assertTrue(TranscriptConsensus.similarity("انا رايح السوق دلوقتي", "أنا رايح السوق دلوقتى") > 0.9)
    }

    @Test fun differentSentencesAreFarApart() {
        assertTrue(TranscriptConsensus.similarity("انا رايح السوق دلوقتي", "هو قال لي مش هاجي النهارده") < 0.5)
        assertEquals(0.0, TranscriptConsensus.similarity("", "كلام"), 0.0)
    }

    @Test fun onlyTheLinesThatDifferAreAsked() {
        val first = listOf(cue(0, 0.0, 3.0, "انا رايح السوق دلوقتي"), cue(1, 3.0, 6.0, "قالتلي انها مش جاية النهارده خالص"), cue(2, 6.0, 8.0, "تمام"))
        val second = listOf(cue(0, 0.1, 2.9, "أنا رايح السوق دلوقتى"), cue(1, 3.1, 5.8, "قال لي انه مش جاي النهارده خالص"), cue(2, 6.0, 8.0, "تمام"))
        val d = TranscriptConsensus.disagreements(first, second)
        assertEquals(listOf(1), d.map { it.cueIndex })
        assertEquals("قال لي انه مش جاي النهارده خالص", d[0].second)
    }

    @Test fun aLineTheSecondEngineHeardNothingOverIsNotAsked() {
        val first = listOf(cue(0, 0.0, 3.0, "كلام طويل بيتقال هنا فعلا"))
        val second = listOf(cue(0, 40.0, 43.0, "حاجة تانية خالص في وقت بعيد"))
        assertTrue(TranscriptConsensus.disagreements(first, second).isEmpty())
        assertEquals(0, TranscriptConsensus.compared(first, second))
    }

    @Test fun theSecondEnginesPhraseSplitInTwoStillMatchesTheFirstOnesLine() {
        val first = listOf(cue(0, 0.0, 6.0, "انا رايح السوق دلوقتي علشان اجيب خضار"))
        val second = listOf(cue(0, 0.0, 3.0, "انا رايح السوق دلوقتي"), cue(1, 3.0, 6.0, "علشان اجيب خضار"))
        assertTrue(TranscriptConsensus.disagreements(first, second).isEmpty())
    }

    @Test fun theMostDifferentLinesComeFirstAndShortOnesAreSkipped() {
        val first = listOf(cue(0, 0.0, 2.0, "نعم"), cue(1, 2.0, 4.0, "الجو حلو النهارده والشمس طالعة"), cue(2, 4.0, 6.0, "هنروح البحر بكره ان شاء الله"))
        val second = listOf(cue(0, 0.0, 2.0, "لا"), cue(1, 2.0, 4.0, "الجو حلو النهارده والشمس طالعه"), cue(2, 4.0, 6.0, "هنروح النادي الاسبوع الجاي"))
        assertEquals(listOf(2), TranscriptConsensus.disagreements(first, second).map { it.cueIndex })
    }

    private val batch = listOf(
        Disagreement(4, "قالتلي انها مش جاية", "قال لي انه مش جاي", 0.5),
        Disagreement(9, "هنروح البحر بكره", "هنروح النادي بكره", 0.6),
        Disagreement(12, "الجو حلو", "الجو جميل جدا", 0.4))

    @Test fun theJudgeCanKeepTakeTheSecondOrJoin() {
        val reply = "1. A\n2. B\n3. C: الجو جميل"
        val chosen = TranscriptConsensus.parseChoices(reply, batch)
        assertEquals(setOf(9, 12), chosen.keys)
        assertEquals("هنروح النادي بكره", chosen[9])
        assertEquals("الجو جميل", chosen[12])
    }

    @Test fun aJoinedLineWithAWordNobodyHeardIsRefused() {
        val chosen = TranscriptConsensus.parseChoices("1. C: قالتلي انها مش جاية ابدا\n2. C: هنروح النادي بكره", batch)
        assertFalse(0 in chosen.keys)
        assertEquals(setOf(9), chosen.keys)
    }

    @Test fun unreadableOrMissingAnswersChangeNothing() {
        assertTrue(TranscriptConsensus.parseChoices(null, batch).isEmpty())
        assertTrue(TranscriptConsensus.parseChoices("I think the first one is better.", batch).isEmpty())
        assertTrue(TranscriptConsensus.parseChoices("7. B", batch).isEmpty())
        assertTrue(TranscriptConsensus.parseChoices("<think>1. B\n2. B</think>\n1. A", batch).isEmpty())
    }

    @Test fun applyKeepsTimesAndSpeakersOfTheFirstEngine() {
        val first = listOf(cue(0, 0.0, 3.0, "أ", "Speaker_1"), cue(1, 3.0, 6.0, "ب", "Speaker_2"))
        val out = TranscriptConsensus.apply(first, mapOf(1 to "جديد"))
        assertEquals("أ", out[0].original)
        assertEquals("جديد", out[1].original)
        assertEquals(3.0, out[1].startSec, 0.0)
        assertEquals("Speaker_2", out[1].speaker)
        assertTrue(TranscriptConsensus.apply(first, emptyMap()) === first)
    }

    @Test fun reportCountsWhereTheWordsCameFrom() {
        val first = listOf(cue(4, 0.0, 3.0, "قالتلي انها مش جاية"), cue(9, 3.0, 6.0, "هنروح البحر بكره"))
        val second = listOf(cue(0, 0.0, 3.0, "قال لي انه مش جاي"), cue(1, 3.0, 6.0, "هنروح النادي بكره"))
        val d = TranscriptConsensus.disagreements(first, second)
        val chosen = mapOf(9 to "هنروح النادي بكره", 4 to "قال مش جاي")
        val r = TranscriptConsensus.report(first, second, d, d.size, chosen)
        assertEquals(2, r.compared)
        assertEquals(1, r.takenFromSecond)
        assertEquals(1, r.merged)
    }
}
