package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.dubbing.DubResume
import com.ahcrazy.video2.data.dubbing.GeminiDubApi
import com.ahcrazy.video2.data.dubbing.GeminiDubConfig
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.data.dubbing.GeminiDubRouter
import com.ahcrazy.video2.data.dubbing.GeminiHttpFailure
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.data.dubbing.GeminiRoutingEvent
import com.ahcrazy.video2.data.dubbing.GeminiStep
import com.ahcrazy.video2.data.dubbing.GeminiTask
import com.ahcrazy.video2.data.dubbing.directGeminiAudio
import com.ahcrazy.video2.data.dubbing.geminiDubHttp
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiOverloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val config = requireNotNull(GeminiDubConfig.from("fixture-api-key"))

    private fun busy(model: GeminiDubModel) = GeminiHttpFailure(DubIssue.GEMINI_SERVICE, null, model, 503)

    @Test fun anOverloadedModelIsRetriedWithBackoffBeforeAnythingElseChanges() = runBlocking<Unit> {
        val waits = mutableListOf<Long>()
        val events = mutableListOf<GeminiRoutingEvent?>()
        val router = GeminiDubRouter(false, update = { events += it }, pause = { waits += it })
        var calls = 0
        val result = router.run(GeminiTask.SCENE) { model -> if (calls++ < 2) throw busy(model) else model }
        assertEquals(GeminiDubModel.DIRECT, result)
        assertEquals(3, calls)
        assertTrue(waits.filter { it >= 2_000 }.size >= 2)
        assertTrue(events.none { it is GeminiRoutingEvent.Switched })
    }

    @Test fun anOverloadedSceneModelFallsBackToTheNextModelEvenWithTheCheckboxOff() = runBlocking<Unit> {
        val used = mutableListOf<GeminiDubModel>()
        val events = mutableListOf<GeminiRoutingEvent?>()
        val router = GeminiDubRouter(false, update = { events += it }, pause = {})
        val result = router.run(GeminiTask.SCENE) { model ->
            used += model
            if (model == GeminiDubModel.DIRECT || model == GeminiDubModel.DIRECT_LITE) throw busy(model) else model
        }
        assertEquals(GeminiDubModel.DIRECT_25, result)
        assertEquals(GeminiDubModel.DIRECT, used.first())
        assertEquals(GeminiDubModel.DIRECT_25, used.last())
        assertEquals(listOf(GeminiDubModel.DIRECT_LITE, GeminiDubModel.DIRECT_25),
            events.filterIsInstance<GeminiRoutingEvent.Switched>().map { it.alternate })
    }

    @Test fun speakerAnalysisStaysOptInBecauseItsAlternateOnlyEstimatesSpeakers() = runBlocking<Unit> {
        val router = GeminiDubRouter(false, pause = {})
        val used = mutableListOf<GeminiDubModel>()
        try {
            router.run(GeminiTask.SPEAKERS) { model -> used += model; throw busy(model) }
            fail()
        } catch (e: GeminiHttpFailure) { assertEquals(503, e.status) }
        assertEquals(setOf(GeminiDubModel.TRANSCRIBE), used.toSet())
    }

    @Test fun whenEveryModelOnAKeyIsBusyTheNextKeyTakesTheSameRequest() = runBlocking<Unit> {
        val events = mutableListOf<GeminiRoutingEvent?>()
        val router = GeminiDubRouter(false, update = { events += it }, pause = {},
            pool = GeminiKeyPool(listOf("a", "b", "c")))
        val keys = mutableListOf<Int>()
        val result = router.runKeyed(GeminiTask.SCENE) { model, key ->
            keys += key
            if (key == 0) throw busy(model) else "key$key"
        }
        assertEquals("key1", result)
        assertEquals(listOf(GeminiRoutingEvent.KeySwitched(GeminiTask.SCENE, 0, 1, 3)),
            events.filterIsInstance<GeminiRoutingEvent.KeySwitched>())
        assertTrue(keys.contains(0) && keys.last() == 1)
    }

    @Test fun whenEveryKeyAndModelIsBusyTheBusyErrorReachesTheCaller() = runBlocking<Unit> {
        val router = GeminiDubRouter(false, pause = {}, pool = GeminiKeyPool(listOf("a", "b")))
        try {
            router.runKeyed(GeminiTask.SCENE) { model, _ -> throw busy(model) }
            fail()
        } catch (e: GeminiHttpFailure) { assertEquals(503, e.status) }
    }

    private fun reply(request: Request, status: Int, json: String) = Response.Builder().protocol(Protocol.HTTP_1_1)
        .request(request).code(status).message("fixture").body(json.toResponseBody()).build()
    private fun ok(vararg parts: JSONObject) = JSONObject().put("candidates", JSONArray(listOf(JSONObject().put("finishReason", "STOP")
        .put("content", JSONObject().put("parts", JSONArray(parts.toList())))))).toString()
    private fun word(label: String, start: String, end: String) = JSONObject().put("audioTranscription",
        JSONObject().put("speakerLabel", label).put("words", JSONArray(listOf(JSONObject().put("word", "w")
            .put("startOffset", start).put("endOffset", end)))))

    /** Five scenes, one cue each. [sceneStatus] decides what the server answers for a scene's cue on this call. */
    private class Server(val sceneStatus: (cue: Int, attempt: Int) -> Int) {
        var speakerCalls = 0
        val sceneCalls = mutableListOf<Int>()
    }

    private fun apiFor(server: Server, w: (Int) -> JSONObject): GeminiDubApi =
        GeminiDubApi(config, geminiDubHttp.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val json = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            val model = request.url.pathSegments.last().substringBefore(':')
            if (model == GeminiDubModel.TRANSCRIBE.id) {
                server.speakerCalls++
                reply(request, 200, ok(w(server.speakerCalls)))
            } else {
                val text = json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                val cue = Regex("\"cue\":(\\d+)").find(text)!!.groupValues[1].toInt()
                server.sceneCalls += cue
                val attempt = server.sceneCalls.count { it == cue }
                val status = server.sceneStatus(cue, attempt)
                if (status != 200) reply(request, status, "busy")
                else reply(request, 200, ok(JSONObject().put("text", """{"speakers":[],"cues":[{"id":$cue,"tone":"warm","reaction":"none","placement":"after"}]}""")))
            }
        }.build())

    private fun fixture(): Pair<java.io.File, com.ahcrazy.video2.core.dubbing.DubPlan> {
        val plan = planDub((0..4).map { SubCue(it + 1, it * 180.0 + 5, it * 180.0 + 6, "Saved cue $it") }, 740.0)
        val pcm = temp.newFile("five-parts-${System.nanoTime()}.pcm")
        RandomAccessFile(pcm, "rw").use { it.setLength(740 * 32_000L) }
        return pcm to plan
    }

    private fun speakerApi(server: Server) = apiFor(server) { i ->
        val offset = if (i == 1) 5 else 15
        word("native", "$offset.1s", "$offset.8s")
    }

    @Test fun aSceneThatFailedIsRetriedAtTheEndInsteadOfBeingSilentlySkipped() = runBlocking<Unit> {
        val (pcm, plan) = fixture()
        val server = Server { cue, attempt -> if (cue == 3 && attempt == 1) 503 else 200 }
        val stages = mutableListOf<GeminiStep>()
        val direction = directGeminiAudio(pcm, plan, speakerApi(server), stage = { stages += it.step }, retryPause = {})
        assertEquals(listOf(1, 2, 3, 4, 5, 3), server.sceneCalls)
        assertEquals(0, direction.skippedScenes)
        assertTrue(stages.contains(GeminiStep.RETRY_SKIPPED))
        assertEquals(5, direction.performance.size)
    }

    @Test fun aSceneThatKeepsFailingIsReportedAndOnlyThatSceneIsRetriedOnTheNextAnalysis() = runBlocking<Unit> {
        val (pcm, plan) = fixture()
        val resume = DubResume(temp.newFolder("resume"))
        val checkpoint = resume.analysis("fixture-signature")
        val failing = Server { cue, _ -> if (cue == 3) 503 else 200 }
        val first = directGeminiAudio(pcm, plan, speakerApi(failing), stage = {}, checkpoint = checkpoint, retryPause = {})
        assertEquals(1, first.skippedScenes)
        assertEquals(4, first.performance.size)
        assertEquals(5, failing.speakerCalls)
        assertTrue(resume.analysisSteps() >= 9)

        // "Resume": same source, healthy servers. No speaker call and no finished scene is paid for again.
        val healthy = Server { _, _ -> 200 }
        val second = directGeminiAudio(pcm, plan, speakerApi(healthy), stage = {}, checkpoint = resume.analysis("fixture-signature"), retryPause = {})
        assertEquals(0, healthy.speakerCalls)
        assertEquals(listOf(3), healthy.sceneCalls)
        assertEquals(0, second.skippedScenes)
        assertEquals(5, second.performance.size)

        // A different source never reuses the saved steps.
        val other = Server { _, _ -> 200 }
        directGeminiAudio(pcm, plan, speakerApi(other), stage = {}, checkpoint = resume.analysis("another-signature"), retryPause = {})
        assertEquals(5, other.speakerCalls)
        assertEquals(5, other.sceneCalls.size)
    }

    @Test fun ifNothingCouldBeAnalysedTheRealErrorStillSurfaces() = runBlocking<Unit> {
        val (pcm, plan) = fixture()
        val dead = Server { _, _ -> 503 }
        try {
            directGeminiAudio(pcm, plan, speakerApi(dead), stage = {}, retryPause = {})
            fail()
        } catch (e: DubFailure) { assertEquals(DubIssue.GEMINI_SERVICE, e.issue) }
    }
}
