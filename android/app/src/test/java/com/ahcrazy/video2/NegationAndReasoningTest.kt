package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubFit
import com.ahcrazy.video2.core.dubbing.DubScript
import com.ahcrazy.video2.core.dubbing.Negation
import com.ahcrazy.video2.core.util.SubtitleText
import org.junit.Assert.*
import org.junit.Test

/**
 * A rewrite or a shortening must never turn a refusal into an agreement (or back), and a reasoning model's `<think>` block must
 * not be read as the answer. Both were reproduced on the app's own functions in the 25 Dec inspection.
 */
class NegationAndReasoningTest {
    // ---- negation -----------------------------------------------------------------------------------------------

    @Test fun aRefusalTurnedIntoAnAgreementIsCaught() {
        assertTrue(Negation.flipped("لا، لن أذهب معك", "أيوه هاجي معاك"))
        assertTrue(Negation.flipped("أنا موافق", "أنا مش موافق"))
        assertTrue(Negation.flipped("لا أريد أن أذهب معك", "أريد أن أذهب معك"))
    }

    @Test fun dialectRewritesOfARefusalAreNotFlips() {
        assertFalse(Negation.flipped("لا أعرف", "معرفش"))
        assertFalse(Negation.flipped("لن أذهب معك", "مش هروح معاك"))
        assertFalse(Negation.flipped("ليس لدي مال", "معنديش فلوس"))
        assertFalse(Negation.flipped("لم يأت أحد", "محدش جه"))
        assertFalse(Negation.flipped("لا أريد", "ما أبغى")) // Gulf: a bare "ما"
        assertFalse(Negation.flipped("لَا تَذْهَب", "ماتروحش")) // with marks on the letters
        assertFalse(Negation.flipped("لا", "لأ"))
    }

    @Test fun linesWithoutANegationAreLeftAlone() {
        assertFalse(Negation.flipped("أنا ذاهب إلى البيت", "أنا رايح البيت"))
        assertFalse(Negation.flipped("ما هذا؟", "إيه ده؟")) // "ما" as a question word
        assertFalse(Negation.flipped("", "x"))
    }

    @Test fun englishAndOtherScriptsAreHandledSafely() {
        assertFalse(Negation.flipped("I do not know", "I don't know"))
        assertTrue(Negation.flipped("I will go", "I won't go"))
        assertTrue(Negation.flipped("Don't go", "Go"))
        assertFalse(Negation.flipped("لا أعرف", "I do not know")) // different scripts are not compared
        assertFalse(Negation.flipped("你好", "再见"))
    }

    @Test fun theScriptPassRefusesAFlippedRewriteAndAsksAgainWithTheReason() {
        val item = DubScript.Item(0, "لا، لن أذهب معك", "No, I won't go with you", 60, null, null)
        val (text, why) = DubScript.judgeAdapted(listOf(item), "1. أيوه هاجي معاك").single()
        assertNull(text)
        assertEquals("negation", why?.reason)
        assertTrue(DubScript.retryUser(listOf(item), listOf(why!!)).contains("yes/no"))
        assertEquals("مش هاجي معاك", DubScript.judgeAdapted(listOf(item), "1. مش هاجي معاك").single().first)
    }

    @Test fun aShorteningThatDropsTheNoIsRefused() {
        val batch = listOf(DubFit.Candidate(0, "لا أريد أن أذهب معك الآن إلى هناك", 24))
        assertNull(DubFit.accept(batch, "1. أريد أن أذهب معك الآن").single())
        assertEquals("لا أريد أن أذهب معك الآن", DubFit.accept(batch, "1. لا أريد أن أذهب معك الآن").single())
    }

    // ---- reasoning blocks ---------------------------------------------------------------------------------------

    @Test fun aThinkBlockWithItsOwnListIsNotTheAnswer() {
        val reply = "<think>\nLet me look at each line.\n1. The first line is a greeting.\n2. The second is a question.\n</think>\n1. أهلا بيك\n2. عامل إيه؟"
        assertEquals(listOf("أهلا بيك", "عامل إيه؟"), SubtitleText.parseNumbered(reply, 2))
    }

    @Test fun otherReasoningShapesAreHandled() {
        assertEquals(listOf("a", "b"), SubtitleText.parseNumbered("<THINKING>plan\n1. x</THINKING>\n1. a\n2. b", 2))
        // some chat templates add the opening tag themselves: only a closing tag is left
        assertEquals(listOf("a", "b"), SubtitleText.parseNumbered("1. my plan\n2. more plan\n</think>\n1. a\n2. b", 2))
        // cut off inside the reasoning: there is no answer
        assertNull(SubtitleText.parseNumbered("<think>\n1. first\n2. second", 2))
        assertEquals("answer", SubtitleText.stripReasoning("<think>x</think> answer"))
        assertEquals("1. a", SubtitleText.stripReasoning("1. a"))
    }

    @Test fun theMeaningCheckIgnoresVerdictsInsideReasoning() {
        val reply = "<think>\n1. OK, so the source says hello and the dub also says hello\n2. BAD? maybe not\n</think>\n1. OK\n2. BAD"
        assertEquals(listOf(false, true), DubScript.parseVerdicts(reply, 2))
    }
}
