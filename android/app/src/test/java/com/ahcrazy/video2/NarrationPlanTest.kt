package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.NarrationGap
import com.ahcrazy.video2.core.dubbing.NarrationPlan
import com.ahcrazy.video2.core.model.SubCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationPlanTest {
    private fun cue(s: Double, e: Double) = SubCue(0, s, e, original = "x")

    @Test fun onlyQuietStretchesLongEnoughAreFound() {
        val cues = listOf(cue(0.0, 5.0), cue(8.0, 12.0), cue(30.0, 33.0))
        val gaps = NarrationPlan.gaps(cues, 60.0)
        // 12 -> 30 and 33 -> 60 are long; 5 -> 8 is not.
        assertEquals(2, gaps.size)
        assertEquals(12.6, gaps[0].startSec, 0.001)
        assertEquals(29.4, gaps[0].endSec, 0.001)
        assertEquals(33.6, gaps[1].startSec, 0.001)
        assertEquals(59.4, gaps[1].endSec, 0.001)
    }

    @Test fun overlappingCaptionsDoNotOpenAFalseGap() {
        val cues = listOf(cue(0.0, 20.0), cue(2.0, 6.0), cue(21.0, 25.0))
        assertTrue(NarrationPlan.gaps(cues, 26.0).isEmpty())
    }

    @Test fun aVideoWithoutCaptionsIsOneBigStretchAndNothingWithoutDuration() {
        assertEquals(1, NarrationPlan.gaps(emptyList(), 100.0).size)
        assertTrue(NarrationPlan.gaps(listOf(cue(0.0, 5.0)), 0.0).isEmpty())
    }

    @Test fun theLongestStretchesWinWhenThereAreTooMany() {
        val cues = (0 until 100).map { cue(it * 20.0 + 14.0, it * 20.0 + 16.0 + (it % 3)) }
        val gaps = NarrationPlan.gaps(cues, 2100.0)
        assertEquals(NarrationPlan.MAX_LINES, gaps.size)
        assertEquals(gaps.sortedBy { it.startSec }, gaps)
    }

    private val gaps = listOf(NarrationGap(10.0, 20.0), NarrationGap(40.0, 50.0), NarrationGap(70.0, 80.0))

    @Test fun theReplyIsReadLineByLineAndFittedToItsStretch() {
        val long = "رجل يقف على سطح عمارة عالية ويتأمل المدينة الواسعة تحت قدميه وهو يفكر في كل شيء حدث " .repeat(3)
        val lines = NarrationPlan.parse("1. رجل يدخل الغرفة ببطء.\n2. -\n3. $long", gaps)
        assertEquals(2, lines.size)
        assertEquals(10.0, lines[0].startSec, 0.0)
        assertEquals("رجل يدخل الغرفة ببطء.", lines[0].text)
        assertEquals(70.0, lines[1].startSec, 0.0)
        assertTrue(lines[1].text.length <= NarrationPlan.maxChars(gaps[2]))
        assertTrue(lines[1].text.startsWith("رجل يقف"))
    }

    @Test fun repeatsNumbersOutOfRangeAndReasoningAreIgnored() {
        val reply = "<think>1. شيء</think>\n1) المطر ينزل على الشارع.\n2: المطر ينزل على الشارع.\n9. خارج\n1. سطر ثاني للرقم واحد"
        val lines = NarrationPlan.parse(reply, gaps)
        assertEquals(1, lines.size) // the same sentence for picture 2 is a repeat; 9 does not exist; the second 1 is ignored
        assertEquals("المطر ينزل على الشارع.", lines[0].text)
    }

    @Test fun noReplyMeansNoLines() {
        assertTrue(NarrationPlan.parse(null, gaps).isEmpty())
        assertTrue(NarrationPlan.parse("لا أستطيع", gaps).isEmpty())
    }

    @Test fun thePromptCarriesEveryLimitAndTheTitleOnOneLine() {
        val p = NarrationPlan.prompt("Title\nwith break", "Egyptian Arabic", gaps)
        assertTrue(p.contains("Egyptian Arabic"))
        assertTrue(p.contains("\"Title with break\""))
        assertTrue(p.contains("3. at most"))
    }

    @Test fun theStillIsTakenJustAfterTheQuietBegins() {
        assertEquals(11.5, NarrationPlan.frameTime(NarrationGap(10.0, 20.0)), 0.0001)
        assertEquals(10.5, NarrationPlan.frameTime(NarrationGap(10.0, 12.0)), 0.0001)
    }
}
