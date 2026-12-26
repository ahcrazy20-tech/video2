package com.ahcrazy.video2

import android.content.Context
import com.ahcrazy.video2.core.net.ModelBench
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.data.ExtraModels
import com.ahcrazy.video2.data.GeminiAttempt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the real three-line Arabic check says about a model, and what the app does with an old "Say OK." verdict. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class ExtraModelsHealthTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val arabic = "1. رايح فين؟\n2. معرفش إيه اللي حصل.\n3. استناني بره."

    @After fun reset() {
        ModelChain.verifiedFront = emptyList(); ModelChain.verifiedExtras = emptyList(); ModelBench.shared.clear()
        ctx.getSharedPreferences("gemini-extra-models", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun aModelThatTranslatesIntoArabicInTimePasses() {
        val h = ExtraModels.verdict(GeminiAttempt.Text(arabic), 4_200)
        assertTrue(h.ok)
        assertTrue(h.note, h.note.startsWith("4.2"))
    }

    @Test fun anAnswerInAnotherLanguageOrTooSlowDoesNotPass() {
        assertFalse(ExtraModels.verdict(GeminiAttempt.Text("1. Where are you going?\n2. I do not know.\n3. Wait outside."), 3_000).ok)
        assertFalse(ExtraModels.verdict(GeminiAttempt.Text("OK"), 1_000).ok)
        val slow = ExtraModels.verdict(GeminiAttempt.Text(arabic), ExtraModels.SLOW_MS + 5_000)
        assertFalse(slow.ok)
        assertTrue(slow.note, slow.note.contains("بطيء"))
    }

    @Test fun aBusyQuotaSaysNothingAboutTheModelButAnErrorDoes() {
        val limited = ExtraModels.verdict(GeminiAttempt.Error(429, "quota"), 500)
        assertFalse(limited.ok); assertTrue(limited.limited)
        val down = ExtraModels.verdict(GeminiAttempt.Error(503, "overloaded"), 500)
        assertFalse(down.ok); assertFalse(down.limited); assertEquals("HTTP 503", down.note)
        val hung = ExtraModels.verdict(GeminiAttempt.Error(0, "no answer within 45 s"), 45_000)
        assertFalse(hung.ok); assertTrue(hung.note, hung.note.contains("45"))
    }

    @Test fun anOldSayOkVerdictDoesNotPutHeliumFirstUntilTheRealCheckRan() {
        val prefs = ctx.getSharedPreferences("gemini-extra-models", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("gemini-helium", true).putBoolean("gemma-4-31b-it", true).commit()
        ExtraModels.load(ctx)
        assertEquals(emptyList<String>(), ModelChain.verifiedFront)
        assertEquals(emptyList<String>(), ModelChain.verifiedExtras)
        prefs.edit().putInt("probeVersion", 2).commit()
        ExtraModels.load(ctx)
        assertEquals(listOf("gemini-helium"), ModelChain.verifiedFront)
        assertEquals(listOf("gemma-4-31b-it"), ModelChain.verifiedExtras)
    }

    @Test fun aChainModelTheDailyCheckFoundUnusableIsBenchedAtStartUntilItsRestIsOver() {
        val now = System.currentTimeMillis()
        val prefs = ctx.getSharedPreferences("gemini-extra-models", Context.MODE_PRIVATE)
        prefs.edit().putLong("benchUntil:gemini-3.6-flash", now + 3_600_000L).putLong("benchUntil:gemini-3.8-flash", now - 1L).commit()
        ModelBench.shared.clear()
        ExtraModels.load(ctx, now)
        assertTrue(ModelBench.shared.isBenched("gemini-3.6-flash"))
        assertFalse("a rest that is over is not applied", ModelBench.shared.isBenched("gemini-3.8-flash"))
    }
}
