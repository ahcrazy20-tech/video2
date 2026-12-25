package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelCompare
import com.ahcrazy.video2.core.net.ModelFamily
import com.ahcrazy.video2.core.net.ModelUsage
import com.ahcrazy.video2.core.net.ProviderAnswer
import com.ahcrazy.video2.core.net.TextRouting
import com.ahcrazy.video2.core.net.TextStage
import org.junit.Assert.*
import org.junit.Test

/** Which provider a dub text step asks first, who judges whom, and the side-by-side comparison of two models. */
class TextRoutingTest {
    private val all = listOf("gemini", "groq", "cerebras", "sambanova", "nvidia", "cohere", "zai", "openrouter")

    @Test fun roomyProvidersComeBeforeGroqAndCohereIsLeftOutWhenAnythingElseHasAKey() {
        assertEquals(listOf("gemini", "cerebras", "nvidia", "groq", "sambanova", "zai", "openrouter"), TextRouting.order(all, TextStage.WORDING))
        assertEquals(listOf("groq"), TextRouting.order(listOf("groq", "cohere"), TextStage.WORDING))
        assertEquals(listOf("cohere"), TextRouting.order(listOf("cohere"), TextStage.WORDING))
        assertEquals(emptyList<String>(), TextRouting.order(emptyList(), TextStage.WORDING))
    }

    @Test fun aJudgeIsAskedOfAnotherFamilyThanTheWriterWhenOneHasAKey() {
        val family = mapOf("gemini" to "google", "cerebras" to "alibaba", "groq" to "openai", "nvidia" to "alibaba")
        val of = { id: String -> family.getValue(id) }
        // The writer was Gemini: the judge goes to another company's model first; Gemini stays as the last resort.
        assertEquals(listOf("cerebras", "nvidia", "groq", "gemini"),
            TextRouting.order(listOf("gemini", "cerebras", "nvidia", "groq"), TextStage.CHECK, avoidFamily = "google", familyOf = of))
        // The writer was Qwen: Gemini judges first.
        assertEquals(listOf("gemini", "groq", "cerebras", "nvidia"),
            TextRouting.order(listOf("gemini", "cerebras", "nvidia", "groq"), TextStage.CHECK, avoidFamily = "alibaba", familyOf = of))
        // Wording never changes order for a family, and a judge with only one family keeps asking it.
        assertEquals(listOf("gemini", "cerebras", "nvidia", "groq"),
            TextRouting.order(listOf("gemini", "cerebras", "nvidia", "groq"), TextStage.WORDING, avoidFamily = "google", familyOf = of))
        assertEquals(listOf("gemini"), TextRouting.order(listOf("gemini"), TextStage.CHECK, avoidFamily = "google", familyOf = of))
    }

    @Test fun aModelNameTellsItsFamily() {
        assertEquals("google", ModelFamily.of("gemini", "gemini-3.8-flash"))
        assertEquals("google", ModelFamily.of("openrouter", "google/gemma-4-31b-it:free"))
        assertEquals("openai", ModelFamily.of("groq", "openai/gpt-oss-120b"))
        assertEquals("alibaba", ModelFamily.of("cerebras", "qwen-3.8-27b"))
        assertEquals("zhipu", ModelFamily.of("nvidia", "z-ai/glm-5.3-flash"))
        assertEquals("nvidia", ModelFamily.of("openrouter", "nvidia/nemotron-3-ultra-550b-a55b:free"))
        assertEquals("sambanova", ModelFamily.of("sambanova", "something-new"))
        // Without the model, the family of what the provider tries first.
        assertEquals("alibaba", ModelFamily.of("cerebras", null))
        assertEquals("google", ModelFamily.ofProvider("gemini"))
    }

    @Test fun theUsageRecordRemembersWhichModelAnsweredLast() {
        val u = ModelUsage()
        assertNull(u.last)
        u.used("groq", "openai/gpt-oss-120b")
        u.used("cerebras", "qwen-3.8-27b")
        assertEquals("cerebras" to "qwen-3.8-27b", u.last)
        assertTrue(ModelChain.preferred("cerebras").contains("qwen-3.8-27b"))
    }

    private val arabicAnswer = ModelCompare.SAMPLE.indices.joinToString("\n") { "${it + 1}. ده سطر عربي رقم ${it + 1}" }

    @Test fun theComparisonReadsEachSideAndCountsArabicLines() {
        assertEquals(30, ModelCompare.SAMPLE.size)
        assertTrue(ModelCompare.user().startsWith("1. Did you see him yesterday?"))
        val a = ModelCompare.side("gemini", ProviderAnswer(arabicAnswer, "gemini-3.8-flash", 4_200L))
        assertEquals(30, a.lines?.size)
        assertEquals(30, a.arabicLines)
        assertNull(a.failure)
        val b = ModelCompare.side("groq", ProviderAnswer(null, null, 2_000L, "HTTP 413: too large"))
        assertNull(b.lines)
        assertEquals("HTTP 413: too large", b.failure)
        val report = ModelCompare.report(a, b, ar = false)
        assertTrue(report, report.startsWith("Gemini · gemini-3.8-flash: 4.2 s, 30 of 30 lines in Arabic\nGroq: no usable answer (HTTP 413: too large)\n"))
        assertTrue(report, report.contains("1. Did you see him yesterday?\n   A: ده سطر عربي رقم 1\n   B: —\n"))
    }

    @Test fun anAnswerThatDoesNotMatchLineByLineIsReportedAsSuch() {
        val s = ModelCompare.side("groq", ProviderAnswer("Sure! Here you go.", "openai/gpt-oss-120b", 1_000L))
        assertNull(s.lines)
        assertEquals("the answer could not be matched line by line", s.failure)
    }
}
