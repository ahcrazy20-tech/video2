package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.FailoverAction
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelCooldowns
import com.ahcrazy.video2.core.net.ModelUsage
import com.ahcrazy.video2.core.util.TranslationContext
import com.ahcrazy.video2.core.util.TranslationPrompts
import org.junit.Assert.*
import org.junit.Test

class ModelChainTest {
    @Test fun statusCodesDecideWhetherToSwitchModel() {
        assertEquals(FailoverAction.COOL_DOWN_AND_NEXT, ModelChain.classify(429))
        assertEquals(FailoverAction.COOL_DOWN_AND_NEXT, ModelChain.classify(503))
        assertEquals(FailoverAction.NEXT_MODEL, ModelChain.classify(404))
        assertEquals(FailoverAction.NEXT_MODEL, ModelChain.classify(500))
        assertEquals(FailoverAction.STOP, ModelChain.classify(401))
        assertEquals(FailoverAction.STOP, ModelChain.classify(400))
    }

    @Test fun providersWithManyModelsGetAChainOthersKeepTheirDefault() {
        assertTrue(ModelChain.modelsFor("groq", "x").size > 1)
        assertTrue(ModelChain.modelsFor("gemini", "x").size > 1)
        assertEquals(listOf("x"), ModelChain.modelsFor("cerebras", "x"))
    }

    @Test fun verifiedExtraModelsJoinTheGeminiChainAfterTheMainOnes() {
        try {
            ModelChain.verifiedExtras = listOf("gemma-4-31b-it", "gemini-3.8-flash")
            val chain = ModelChain.modelsFor("gemini", "x")
            assertEquals("gemma-4-31b-it", chain.last())
            assertEquals(1, chain.count { it == "gemini-3.8-flash" })
            assertEquals(listOf("x"), ModelChain.modelsFor("cerebras", "x"))
        } finally { ModelChain.verifiedExtras = emptyList() }
    }

    @Test fun limitedModelIsSkippedUntilItsCooldownEnds() {
        var t = 1_000L
        val c = ModelCooldowns { t }
        c.coolDown("groq/a", 30_000)
        assertEquals(listOf("groq/b"), c.available(listOf("groq/a", "groq/b")))
        t += 31_000
        assertEquals(listOf("groq/a", "groq/b"), c.available(listOf("groq/a", "groq/b")))
    }

    @Test fun ifEveryModelIsCoolingTheFirstToRecoverIsTried() {
        var t = 0L
        val c = ModelCooldowns { t }
        c.coolDown("p/a", 50_000); c.coolDown("p/b", 10_000)
        assertEquals(listOf("p/b"), c.available(listOf("p/a", "p/b")))
    }

    @Test fun cooldownIsCappedAndHasADefault() {
        var t = 0L
        val c = ModelCooldowns { t }
        c.coolDown("p/a", 99 * 3_600_000L)
        t = ModelChain.MAX_COOLDOWN_MS + 1
        assertFalse(c.isCooling("p/a"))
        c.coolDown("p/b", null)
        t += ModelChain.DEFAULT_COOLDOWN_MS - 1
        assertTrue(c.isCooling("p/b"))
    }

    @Test fun usageSummaryNamesTheModelsAndSwitches() {
        val u = ModelUsage()
        assertNull(u.summary())
        u.used("groq", "openai/gpt-oss-120b"); u.used("groq", "openai/gpt-oss-120b"); u.used("gemini", "gemini-3.8-flash")
        u.switched()
        val s = u.summary()!!
        assertTrue(s.contains("Groq · gpt-oss-120b ×2"))
        assertTrue(s.contains("Gemini · gemini-3.8-flash ×1"))
        assertTrue(s.contains("تبديل تلقائي 1"))
    }

    @Test fun autoSourcePromptHandlesMixedLanguages() {
        val auto = TranslationPrompts.translatorSystem("Arabic", null, TranslationContext())
        assertTrue(auto.contains("several spoken languages"))
        assertFalse(TranslationPrompts.translatorSystem("Arabic", "English", TranslationContext()).contains("several spoken languages"))
    }
}
