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

    @Test fun aTooLargeRequestOrAProblemWithOnlyThatModelMovesToTheNextModel() {
        // Groq answers 413 when a request is over that model's per-minute tokens: another model may take it.
        assertEquals(FailoverAction.NEXT_MODEL, ModelChain.classify(413, "Request too large for model on tokens per minute"))
        assertEquals(FailoverAction.NEXT_MODEL, ModelChain.classify(400, """{"error":{"message":"The model `x` does not exist"}}"""))
        assertEquals(FailoverAction.NEXT_MODEL, ModelChain.classify(400, "model_decommissioned"))
        assertEquals(FailoverAction.NEXT_MODEL, ModelChain.classify(400, "Unknown model: foo"))
        // A rejected key or a malformed request is the same for every model.
        assertEquals(FailoverAction.STOP, ModelChain.classify(400, "API key not valid"))
        assertEquals(FailoverAction.STOP, ModelChain.classify(401, "model not found"))
    }

    @Test fun theChainsOfTheOtherKeyedProvidersNoLongerStartWithRetiredModels() {
        assertEquals("qwen-3.8-27b", ModelChain.preferred("cerebras").first())
        assertTrue(ModelChain.preferred("nvidia").none { it.contains("nemotron-3-super-120b") })
        assertTrue(ModelChain.preferred("openrouter").none { it == "openai/gpt-oss-120b:free" })
        assertTrue(ModelChain.preferred("openrouter").all { it.endsWith(":free") })
    }

    @Test fun aModelThatLeftTheProvidersListIsDroppedButAChainIsNeverEmptied() {
        try {
            ModelChain.live = mapOf("groq" to setOf("openai/gpt-oss-120b", "openai/gpt-oss-20b", "some/other"))
            assertEquals(listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b"), ModelChain.modelsFor("groq", "x"))
            // A list that holds none of the chain (or is too short to be trusted) changes nothing.
            ModelChain.live = mapOf("groq" to setOf("a", "b", "c"))
            assertEquals(ModelChain.preferred("groq"), ModelChain.modelsFor("groq", "x"))
            ModelChain.live = mapOf("groq" to setOf("openai/gpt-oss-20b"))
            assertEquals(ModelChain.preferred("groq"), ModelChain.modelsFor("groq", "x"))
            ModelChain.live = mapOf("gemini" to setOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.1-flash-lite", "gemma-4-31b-it"))
            assertEquals(listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.1-flash-lite"), ModelChain.modelsFor("gemini", "x"))
        } finally { ModelChain.live = emptyMap() }
    }

    @Test fun aModelThatFailedTheArabicProbeIsLeftOutUnlessItIsTheOnlyOne() {
        try {
            ModelChain.rejected = setOf("groq/openai/gpt-oss-120b")
            assertEquals(listOf("qwen/qwen3.8-27b", "openai/gpt-oss-20b"), ModelChain.modelsFor("groq", "x"))
            ModelChain.rejected = setOf("cohere/x")
            assertEquals(listOf("x"), ModelChain.modelsFor("cohere", "x"))
        } finally { ModelChain.rejected = emptySet() }
    }

    @Test fun providersWithManyModelsGetAChainOthersKeepTheirDefault() {
        assertTrue(ModelChain.modelsFor("groq", "x").size > 1)
        assertTrue(ModelChain.modelsFor("gemini", "x").size > 1)
        assertEquals(listOf("x"), ModelChain.modelsFor("cohere", "x"))
    }

    @Test fun verifiedExtraModelsJoinTheGeminiChainAfterTheMainOnes() {
        try {
            ModelChain.verifiedExtras = listOf("gemma-4-31b-it", "gemini-3.8-flash")
            val chain = ModelChain.modelsFor("gemini", "x")
            assertEquals("gemma-4-31b-it", chain.last())
            assertEquals(1, chain.count { it == "gemini-3.8-flash" })
            assertEquals(listOf("x"), ModelChain.modelsFor("cohere", "x"))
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
