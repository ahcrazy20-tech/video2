package com.ahcrazy.video2

import android.content.Context
import com.ahcrazy.video2.core.net.ModelBench
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.data.ExtraModels
import com.ahcrazy.video2.data.GeminiAttempt
import com.ahcrazy.video2.core.net.ChatClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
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
        ModelChain.live = emptyMap()
        ctx.getSharedPreferences("gemini-extra-models", Context.MODE_PRIVATE).edit().clear().commit()
        ExtraModels.load(ctx)
    }

    /** Answers like Google: [answer] gives the HTTP status for a model, 200 = the three Arabic lines. */
    private fun google(asked: MutableList<String> = mutableListOf(), answer: (String) -> Int): ChatClient =
        ChatClient(OkHttpClient.Builder().addInterceptor { chain ->
            val body = okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            val model = JSONObject(body).getString("model")
            asked += model
            val code = answer(model)
            val text = if (code == 200) JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("message", JSONObject().put("content", arabic)))).toString()
                else """{"error":{"code":$code,"message":"x"}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())

    private fun check(chat: ChatClient, live: (String) -> ExtraModels.LiveCheck = { ExtraModels.LiveCheck(false, "x") }) =
        ExtraModels.probe(ctx, listOf("key-one", "key-two"), chat = chat, live = { m, _ -> live(m) }, transcribes = { false })

    @Test fun onlyFreeTextModelsTheAppDoesNotKnowAreNew() {
        val listed = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-helium", "gemma-4-31b-it", "gemini-robotics-er-2-preview", // known
            "gemini-4-carbon", "gemini-4-neon", "gemini-3.1-pro-preview", "gemini-2.5-pro", // no free tier
            "gemini-3.5-flash", "gemini-3.7-flash", "gemini-2.5-flash", "gemini-flash-latest", "gemini-3.6-flash-001", // another name of a known model
            "gemini-4-live", "gemini-3.8-flash-tts", "gemini-3.1-flash-image", "gemini-embedding-2", "gemini-transcribe-1", "gemini-decision-2",
            "gemini-2.0-flash", "gemma-3-27b-it", "lyria-4", "imagen-4.0-generate",
            "gemini-xenon", "gemma-5-40b-it")
        assertEquals(listOf("gemma-5-40b-it", "gemini-xenon"), ExtraModels.unknownTextModels(listed))
    }

    @Test fun aNewModelThatPassesJoinsAsExtraCapacityAndOneWithNoFreeQuotaIsLeftAloneForAWeek() {
        ModelChain.live = mapOf("gemini" to setOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-xenon", "gemini-argentum"))
        val asked = mutableListOf<String>()
        val lines = check(google(asked) { if (it == "gemini-argentum") 429 else if (it == "gemini-xenon" || it == "gemma-4-31b-it") 200 else 503 })
        assertEquals(listOf("gemini-xenon", "gemma-4-31b-it"), ModelChain.verifiedExtras)
        assertTrue(lines.any { it.startsWith("✓ gemini-xenon") })
        assertTrue("gemini-argentum" in asked)
        asked.clear()
        check(google(asked) { 200 })
        assertFalse("a new name that failed is not asked again the same week", "gemini-argentum" in asked)
        assertTrue("gemini-xenon" in asked)
    }

    @Test fun aSpentQuotaDuringTheCheckDoesNotThrowOutAModelThatHadPassed() {
        check(google { 200 })
        assertEquals("gemini-helium", ModelChain.verifiedFront.first())
        check(google { if (it == "gemini-helium") 429 else 200 })
        assertEquals("gemini-helium", ModelChain.verifiedFront.first())
        check(google { if (it == "gemini-helium") 503 else 200 })
        assertFalse("gemini-helium" in ModelChain.verifiedFront)
    }

    // Build 536 log: the connection dropped in the last minute of the check and Gemma, 2.5-lite, the robotics model and transcribe-1 were thrown out.
    @Test fun aLostConnectionStopsTheCheckAndKeepsWhatWasKnown() {
        assertTrue(ExtraModels.check(ctx, listOf("key-one", "key-two"), chat = google { 200 }, live = { _, _ -> ExtraModels.LiveCheck(true, "x") }, transcribes = { true }).complete)
        val front = ModelChain.verifiedFront; val extras = ModelChain.verifiedExtras
        assertTrue("gemma-4-31b-it" in extras)
        val asked = mutableListOf<String>()
        val dead = ChatClient(OkHttpClient.Builder().addInterceptor { chain ->
            asked += "x"; throw java.net.UnknownHostException("Unable to resolve host \"generativelanguage.googleapis.com\"") }.build())
        val report = ExtraModels.check(ctx, listOf("key-one", "key-two"), chat = dead, live = { _, _ -> error("not asked without a connection") }, transcribes = { null })
        assertFalse(report.complete)
        assertEquals("two models on two keys, then it is the connection", 4, asked.size)
        assertEquals(front, ModelChain.verifiedFront)
        assertEquals(extras, ModelChain.verifiedExtras)
        assertTrue(ExtraModels.isVerified("gemini-4-live"))
        assertTrue(ExtraModels.isVerified(ExtraModels.TRANSCRIBE))
        assertFalse("no model is benched for it", ModelBench.shared.isBenched("gemini-3.8-flash"))
    }

    @Test fun aLiveVoiceIsUsedOnlyAfterItReadALineAndALostConnectionChangesNothing() {
        assertFalse(ExtraModels.isVerified("gemini-4-live"))
        val lines = check(google { 200 }) { m -> ExtraModels.LiveCheck(m == "gemini-4-live", "note") }
        assertTrue(ExtraModels.isVerified("gemini-4-live"))
        assertFalse(ExtraModels.isVerified("gemini-3.8-live"))
        assertTrue(lines.any { it.startsWith("✓ gemini-4-live") })
        check(google { 200 }) { ExtraModels.LiveCheck(false, "offline", offline = true) }
        assertTrue(ExtraModels.isVerified("gemini-4-live"))
        check(google { 200 }) { ExtraModels.LiveCheck(false, "said something else") }
        assertFalse(ExtraModels.isVerified("gemini-4-live"))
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
        assertFalse(hung.ok); assertTrue(hung.note, hung.note.contains("45")); assertFalse(hung.unknown)
        val lost = ExtraModels.verdict(GeminiAttempt.Error(0, "Unable to resolve host \"generativelanguage.googleapis.com\""), 20)
        assertFalse(lost.ok); assertTrue(lost.offline)
        assertFalse(ExtraModels.verdict(GeminiAttempt.Error(0, "empty reply (finish_reason=length)"), 900).unknown)
        assertFalse(ExtraModels.verdict(GeminiAttempt.refused("SAFETY"), 900).unknown)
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
