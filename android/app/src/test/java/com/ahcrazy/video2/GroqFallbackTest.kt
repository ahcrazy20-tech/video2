package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GROQ_MAX_CHARS
import com.ahcrazy.video2.core.dubbing.GeminiCharacter
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiMatch
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.GeminiPerformance
import com.ahcrazy.video2.core.dubbing.GeminiReaction
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.geminiPresets
import com.ahcrazy.video2.core.dubbing.groqArabicVoices
import com.ahcrazy.video2.core.dubbing.groqChunks
import com.ahcrazy.video2.core.dubbing.groqEnglishVoices
import com.ahcrazy.video2.core.dubbing.groqVoiceFor
import com.ahcrazy.video2.core.dubbing.isMostlyArabic
import com.ahcrazy.video2.core.dubbing.monoPcm16Header
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.dubbing.DubResume
import com.ahcrazy.video2.data.dubbing.GeminiDubApi
import com.ahcrazy.video2.data.dubbing.GeminiDubConfig
import com.ahcrazy.video2.data.dubbing.GeminiDubMedia
import com.ahcrazy.video2.data.dubbing.GeminiDubRouter
import com.ahcrazy.video2.data.dubbing.GeminiDubSession
import com.ahcrazy.video2.data.dubbing.GeminiKeyPool
import com.ahcrazy.video2.data.dubbing.GeminiSpeechFallback
import com.ahcrazy.video2.data.dubbing.GroqDubConfig
import com.ahcrazy.video2.data.dubbing.GroqDubEngine
import com.ahcrazy.video2.data.dubbing.GroqSpeechFallback
import com.ahcrazy.video2.data.dubbing.directionFromJson
import com.ahcrazy.video2.data.dubbing.directionToJson
import com.ahcrazy.video2.data.dubbing.geminiDubHttp
import com.ahcrazy.video2.data.dubbing.loadDubSource
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroqFallbackTest {
    @get:Rule val temp = TemporaryFolder()
    private val options = GeminiOptions(true, true, egyptianArabic = true)

    // ---- text splitting and voices ----

    @Test fun longLinesSplitAtSentencesThenWordsWithoutLosingAnything() {
        val text = "هو قال إنه جاي بكرة، بس أنا مش مصدق. " .repeat(12).trim()
        val pieces = groqChunks(text)
        assertTrue(pieces.size > 1)
        assertTrue(pieces.all { it.length <= GROQ_MAX_CHARS && it.isNotBlank() })
        assertEquals(text.split(" ").filter { it.isNotEmpty() }, pieces.joinToString(" ").split(" ").filter { it.isNotEmpty() })
        assertEquals(listOf("short"), groqChunks("  <i>short</i> "))
        assertTrue(groqChunks("   ").isEmpty())
        val noSpaces = "ا".repeat(500)
        assertEquals(noSpaces, groqChunks(noSpaces).joinToString(""))
    }

    @Test fun arabicIsDetectedByScript() {
        assertTrue(isMostlyArabic("إنت سمعت؟"))
        assertFalse(isMostlyArabic("Did you hear that?"))
    }

    @Test fun maleSpeakersGetMaleVoicesAndFemaleGetFemaleAndTheyStayConsistent() {
        val direction = direction(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE, GeminiRegister.MASCULINE))
        // cues 1..3 belong to speakers 1..3
        val voices = (1..3).map { groqVoiceFor(direction, it, arabic = true) }
        assertTrue(voices.all { it.first == groqArabicVoices.model })
        assertTrue(voices[0].second in groqArabicVoices.masculine)
        assertTrue(voices[1].second in groqArabicVoices.feminine)
        assertTrue(voices[2].second in groqArabicVoices.masculine)
        assertNotEquals(voices[0].second, voices[2].second)
        assertEquals(voices[0], groqVoiceFor(direction, 1, arabic = true))
        val english = groqVoiceFor(direction, 2, arabic = false)
        assertEquals(groqEnglishVoices.model, english.first)
        assertTrue(english.second in groqEnglishVoices.feminine)
    }

    // ---- Groq engine ----

    @Test fun groqWaitsOutARateLimitThenReturnsTheAudioAndNeverPutsTheKeyInTheUrl() = runBlocking<Unit> {
        val requests = mutableListOf<Request>()
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            if (++calls == 1) reply(chain.request(), 429, "{}", "Retry-After" to "3")
            else Response.Builder().protocol(Protocol.HTTP_1_1).request(chain.request()).code(200).message("ok")
                .body(wav(1_000).toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        val waits = mutableListOf<Long>()
        var now = 0L
        val engine = GroqDubEngine(requireNotNull(GroqDubConfig.from("gsk_fixture_key")), http,
            pause = { waits += it; now += it }, clock = { now })
        val out = temp.newFile("groq.wav")
        val hint = engine.synthesize(groqArabicVoices.model, "abdullah", "أهلًا يا صاحبي", 4, out)
        assertEquals(SpeechPcmHint.HEADER, hint)
        assertEquals(1_000, readSpeechWav(out).samples.first().toInt())
        // The 3 s Retry-After first, then the rest of the 4.5 s gap between Groq requests.
        assertEquals(listOf(3_000L, 1_500L), waits)
        val request = requests.last()
        assertNull(request.url.query)
        assertEquals("Bearer gsk_fixture_key", request.header("Authorization"))
        val body = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertTrue(body.contains("\"voice\":\"abdullah\"") && body.contains("\"response_format\":\"wav\""))
    }

    @Test fun aLongLineIsSentInPiecesAndJoinedInOrderWithAGapBetweenRequests() = runBlocking<Unit> {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().protocol(Protocol.HTTP_1_1).request(chain.request()).code(200).message("ok")
                .body(wav(calls * 1_000).toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        var now = 0L
        val waits = mutableListOf<Long>()
        val engine = GroqDubEngine(requireNotNull(GroqDubConfig.from("gsk_fixture_key")), http,
            pause = { waits += it; now += it }, clock = { now })
        val out = temp.newFile("joined.wav")
        engine.synthesize(groqArabicVoices.model, "lulwa", "جملة طويلة جدا ".repeat(30), 1, out)
        assertTrue(calls > 1)
        val samples = readSpeechWav(out).samples
        assertEquals(calls * 6, samples.size)
        assertEquals(1_000, samples.first().toInt())
        assertEquals(calls * 1_000, samples.last().toInt())
        assertTrue(waits.size == calls - 1 && waits.all { it == 4_500L })
    }

    @Test fun groqErrorsMapToClearIssues() = runBlocking<Unit> {
        suspend fun issue(code: Int, body: String = "{}"): DubIssue {
            val http = OkHttpClient.Builder().addInterceptor { reply(it.request(), code, body) }.build()
            val engine = GroqDubEngine(requireNotNull(GroqDubConfig.from("gsk_fixture_key")), http, pause = {})
            return try { engine.synthesize(groqArabicVoices.model, "abdullah", "نص", 2, temp.newFile()); error("expected failure") }
            catch (e: DubFailure) { assertEquals(2, e.line); e.issue }
        }
        assertEquals(DubIssue.GROQ_AUTH, issue(401))
        assertEquals(DubIssue.GROQ_TERMS, issue(400, """{"error":{"message":"The model requires terms acceptance"}}"""))
        assertEquals(DubIssue.GROQ_LIMIT, issue(429))
        assertEquals(DubIssue.GROQ_SERVICE, issue(500))
    }

    // ---- session: fallback and checkpoint ----

    private fun direction(registers: List<GeminiRegister>): GeminiDirection {
        val cast = registers.mapIndexed { i, r ->
            GeminiCharacter(i + 1, r, geminiPresets.filter { it.register == r }[i % 2])
        }
        return GeminiDirection(cast, registers.indices.associate { it + 1 to GeminiMatch(it + 1, false) },
            mapOf(1 to GeminiPerformance(GeminiTone.WARM, GeminiReaction.LAUGH, true)))
    }

    private fun session(resume: DubResume?, requests: MutableList<Request>, speakers: GeminiDirection? = null,
                        pool: GeminiKeyPool = GeminiKeyPool(listOf("only")), status: () -> Int): Triple<GeminiDubSession, GeminiDubApi, List<DubLine>> {
        // The app created by Robolectric installs a shared usage ledger that remembers a spent daily quota; these tests script the quota themselves.
        com.ahcrazy.video2.core.net.UsageLedgers.shared = null
        val subs = temp.newFile("captions-${System.nanoTime()}.srt").apply { writeText("""
            1
            00:00:01,000 --> 00:00:01,900
            إنت سمعت؟

            2
            00:00:03,000 --> 00:00:03,900
            أيوه، سمعت.

            3
            00:00:05,000 --> 00:00:05,900
            خلّينا نروح.
        """.trimIndent()) }
        val mediaFile = temp.newFile("media-${System.nanoTime()}.mp4").apply { writeText("video") }
        val video = SavedVideo(id = "resume-fixture", title = "t", sourceUrl = "https://example.invalid/v", localPath = mediaFile.path,
            durationSec = 7.0, subtitleFiles = mapOf("target" to subs.path), subtitleTargetLang = "ar")
        val source = runBlocking { loadDubSource(video) }
        val media = GeminiDubMedia.from(video, source)
        val http = geminiDubHttp.newBuilder().addInterceptor { chain ->
            requests += chain.request()
            when (status()) {
                200 -> reply(chain.request(), 200, """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"inlineData":{
                    "mimeType":"audio/wav","data":"${Base64.getEncoder().encodeToString(geminiWav())}"}}]}}]}""")
                else -> reply(chain.request(), 429, """{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","details":[
                    {"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[
                    {"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier","quotaValue":"20"}]}]}}""")
            }
        }.build()
        val router = GeminiDubRouter(false, pause = { error("a daily limit must not wait") }, pool = pool)
        val api = GeminiDubApi(requireNotNull(GeminiDubConfig.from("fixture-api-key")), http, router)
        val cast = speakers ?: direction(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE, GeminiRegister.MASCULINE))
        return Triple(GeminiDubSession(source, media, cast, resume), api, source.plan.lines)
    }

    /** Lines 1 and 3 are one speaker (male), line 2 another (female). */
    private fun sharedSpeakers(): GeminiDirection {
        val cast = listOf(GeminiCharacter(1, GeminiRegister.MASCULINE, geminiPresets.first { it.register == GeminiRegister.MASCULINE }),
            GeminiCharacter(2, GeminiRegister.FEMININE, geminiPresets.first { it.register == GeminiRegister.FEMININE }))
        return GeminiDirection(cast, mapOf(1 to GeminiMatch(1, false), 2 to GeminiMatch(2, false), 3 to GeminiMatch(1, false)), emptyMap())
    }

    private class FakeFallback : GeminiSpeechFallback {
        override var active = false
        val lines = mutableListOf<Int>()
        override suspend fun activate() { active = true }
        override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
            lines += line.number
            output.writeBytes(wav(2_000))
            return SpeechPcmHint.HEADER
        }
    }

    @Test fun whenGeminiIsExhaustedTheRestGoesToGroqAndFinishedLinesAreKept() = runBlocking<Unit> {
        val requests = mutableListOf<Request>()
        var status = 200
        val resume = DubResume(temp.newFolder("resume"))
        val (session, api, lines) = session(resume, requests) { status }
        val fallback = FakeFallback()
        val out = temp.newFile("line.wav")
        // Line 1 comes from Gemini...
        assertEquals(SpeechPcmHint.GEMINI_PCM16, session.synthesize(api, options, lines[0], out, fallback))
        assertFalse(fallback.active)
        // ...then the quota runs out: line 2 and everything after is Groq, and Gemini isn't asked again.
        status = 429
        assertEquals(SpeechPcmHint.GEMINI_PCM16, session.synthesize(api, options, lines[1], out, fallback))
        assertTrue(fallback.active)
        val sent = requests.size
        assertEquals(SpeechPcmHint.GEMINI_PCM16, session.synthesize(api, options, lines[2], out, fallback))
        assertEquals(sent, requests.size)
        assertEquals(listOf(2, 3), fallback.lines)
        // Line 1 is still the Gemini take (cached): no new request and not Groq.
        assertEquals(SpeechPcmHint.GEMINI_PCM16, session.synthesize(api, options, lines[0], out, fallback))
        assertEquals(sent, requests.size)
        assertEquals(listOf(2, 3), fallback.lines)
    }

    @Test fun withoutAFallbackTheLimitStillSurfacesAsBefore() = runBlocking<Unit> {
        val (session, api, lines) = session(null, mutableListOf()) { 429 }
        val failure = runCatching { session.synthesize(api, options, lines[0], temp.newFile()) }.exceptionOrNull() as DubFailure
        assertEquals(DubIssue.GEMINI_LIMIT, failure.issue)
        assertEquals(1, failure.line)
    }

    private class ScriptedVoice(private val works: (Int) -> Boolean, private val value: Int) : GeminiSpeechFallback {
        override var active = false
        val lines = mutableListOf<Int>()
        override suspend fun activate() { active = true }
        override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
            lines += line.number
            if (!works(line.number)) throw DubFailure(DubIssue.SYNTHESIS, line.number)
            output.writeBytes(wav(value))
            return SpeechPcmHint.HEADER
        }
    }

    @Test fun geminiThenGroqThenEdgeThenARestartNeverGeneratesAFinishedLineAgain() = runBlocking<Unit> {
        val dir = temp.newFolder("e2e")
        val out = temp.newFile("e2e.wav")
        val requests = mutableListOf<Request>()
        // Gemini is exhausted from the start. Groq speaks line 1 and then breaks; Edge speaks lines 2 and 3.
        val groq = ScriptedVoice({ it == 1 }, 1_111)
        val edge = ScriptedVoice({ true }, 3_333)
        val chain = com.ahcrazy.video2.data.dubbing.ChainedSpeechFallback(groq, edge)
        val (first, api, lines) = session(DubResume(dir), requests) { 429 }
        lines.forEach { first.synthesize(api, options, it, out, chain) }
        assertEquals(listOf(1, 2), groq.lines)
        assertEquals(listOf(2, 3), edge.lines)
        // The app restarts: new session, same checkpoint folder, every engine is now broken.
        val deadGroq = ScriptedVoice({ false }, 0); val deadEdge = ScriptedVoice({ false }, 0)
        val again = mutableListOf<Request>()
        val (second, api2, lines2) = session(DubResume(dir), again) { 429 }
        second.startRender()
        val values = lines2.map {
            second.synthesize(api2, options, it, out, com.ahcrazy.video2.data.dubbing.ChainedSpeechFallback(deadGroq, deadEdge))
            readSpeechWav(out, SpeechPcmHint.GEMINI_PCM16).samples.first().toInt()
        }
        assertEquals(listOf(1_111, 3_333, 3_333), values)
        assertTrue(deadGroq.lines.isEmpty() && deadEdge.lines.isEmpty())
        assertTrue(again.isEmpty())
        assertEquals(3, second.resumedLines)
    }

    @Test fun aLineNoEngineCanSpeakIsSkippedNotFatalAndALaterRetryDoesOnlyThatLine() = runBlocking<Unit> {
        val dir = temp.newFolder("skip")
        val out = temp.newFile("skip.wav")
        val groq = ScriptedVoice({ it != 2 }, 1_111)
        val edge = ScriptedVoice({ it != 2 }, 3_333)
        val (session, api, lines) = session(DubResume(dir), mutableListOf()) { 429 }
        val chain = com.ahcrazy.video2.data.dubbing.ChainedSpeechFallback(groq, edge)
        val unspoken = mutableListOf<Int>()
        for (line in lines) try { session.synthesize(api, options, line, out, chain) }
            catch (e: com.ahcrazy.video2.data.dubbing.SkipDubLine) { unspoken += e.line }
        assertEquals(listOf(2), unspoken)
        val retryGroq = ScriptedVoice({ true }, 2_222)
        val (again, api2, lines2) = session(DubResume(dir), mutableListOf()) { 429 }
        lines2.forEach { again.synthesize(api2, options, it, out, com.ahcrazy.video2.data.dubbing.ChainedSpeechFallback(retryGroq, edge)) }
        assertEquals(listOf(2), retryGroq.lines)
    }

    @Test fun theThreePointOneModelNeverGetsSpeechMetadataBecauseItAnswers400() {
        fun body(model: com.ahcrazy.video2.data.dubbing.GeminiDubModel) = okio.Buffer().also {
            com.ahcrazy.video2.data.dubbing.takeRequest(com.ahcrazy.video2.core.dubbing.GeminiTake("Kore", "x", "warm", "ar-EG"), model).writeTo(it)
        }.readUtf8()
        assertFalse(body(com.ahcrazy.video2.data.dubbing.GeminiDubModel.SPEAK_31).contains("speech_metadata"))
        assertTrue(body(com.ahcrazy.video2.data.dubbing.GeminiDubModel.SPEAK).contains("speech_metadata"))
        assertTrue(body(com.ahcrazy.video2.data.dubbing.GeminiDubModel.SPEAK_LITE).contains("speech_metadata"))
    }

    @Test fun aRestartResumesFromTheSavedLinesWithoutNewRequests() = runBlocking<Unit> {
        val dir = temp.newFolder("checkpoint")
        val requests = mutableListOf<Request>()
        val (first, api, lines) = session(DubResume(dir), requests) { 200 }
        val out = temp.newFile("a.wav")
        first.synthesize(api, options, lines[0], out)
        first.synthesize(api, options, lines[1], out)
        assertEquals(2, requests.size)
        // New process: new session and API, same checkpoint folder, and now Gemini would answer 429.
        val again = mutableListOf<Request>()
        val (second, api2, lines2) = session(DubResume(dir), again) { 429 }
        second.startRender()
        second.synthesize(api2, options, lines2[0], out)
        second.synthesize(api2, options, lines2[1], out)
        assertEquals(0, again.size)
        assertEquals(2, second.resumedLines)
        assertEquals(6, readSpeechWav(out, SpeechPcmHint.GEMINI_PCM16).samples.size)
        val failure = runCatching { second.synthesize(api2, options, lines2[2], out) }.exceptionOrNull() as DubFailure
        assertEquals(DubIssue.GEMINI_LIMIT, failure.issue)
    }

    @Test fun parallelPrefetchOnlyGeneratesMissingLinesAndTheRenderThenNeedsNoRequests() = runBlocking<Unit> {
        val dir = temp.newFolder("prefetch")
        val requests = mutableListOf<Request>()
        val (first, api, lines) = session(DubResume(dir), requests) { 200 }
        first.synthesize(api, options, lines[0], temp.newFile("seed.wav")) // line 1 was finished by an earlier run
        requests.clear()
        val lanes = listOf(com.ahcrazy.video2.data.dubbing.TtsLane(0, com.ahcrazy.video2.data.dubbing.GeminiDubModel.SPEAK),
            com.ahcrazy.video2.data.dubbing.TtsLane(0, com.ahcrazy.video2.data.dubbing.GeminiDubModel.SPEAK_LITE))
        val settings = com.ahcrazy.video2.data.dubbing.TtsSettings(mixModels = true)
        val scheduler = com.ahcrazy.video2.data.dubbing.TtsScheduler(lanes, settings, paceMs = 40) // a real pause lets the second lane start while the first waits
        val outcome = first.prefetchSpeech(api, options, scheduler) {}!!
        assertEquals(setOf(2, 3), outcome.done)
        assertEquals(2, requests.size)
        val models = requests.map { it.url.encodedPath.substringAfterLast('/').substringBefore(':') }.toSet()
        assertEquals(setOf("gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts"), models)
        // The in-order render now finds every line ready, and a second prefetch (a resume) has nothing left to do.
        lines.forEach { first.synthesize(api, options, it, temp.newFile()) }
        assertEquals(2, requests.size)
        assertNull(first.prefetchSpeech(api, options, scheduler) {})
    }

    @Test fun savedSpeakerAnalysisIsReusedOnlyForTheSameSourceAndCoveringEveryCue() {
        val plan = planDub(listOf(SubCue(0, 1.0, 1.9, "إنت سمعت؟"), SubCue(1, 3.0, 3.9, "أيوه"), SubCue(2, 5.0, 5.9, "تمام")), 7.0)
        val original = direction(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE, GeminiRegister.MASCULINE))
        val json = directionToJson("sig-1", original)
        val restored = requireNotNull(directionFromJson(org.json.JSONObject(json.toString()), "sig-1", plan))
        assertEquals(original, restored)
        assertNull(directionFromJson(json, "other-source", plan))
        val partial = original.copy(matches = original.matches - 3)
        assertNull(directionFromJson(directionToJson("sig-1", partial), "sig-1", plan))
    }

    @Test fun theGroqFallbackActivatesOnceAndKeepsTheCastRegister() = runBlocking<Unit> {
        var switched = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().protocol(Protocol.HTTP_1_1).request(chain.request()).code(200).message("ok")
                .body(wav(1_000).toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        val fallback = GroqSpeechFallback(GroqDubEngine(requireNotNull(GroqDubConfig.from("gsk_fixture_key")), http, pause = {})) { switched++ }
        fallback.activate(); fallback.activate()
        assertTrue(fallback.active)
        assertEquals(1, switched)
        val dir = direction(listOf(GeminiRegister.MASCULINE, GeminiRegister.FEMININE))
        val out = temp.newFile("g.wav")
        fallback.synthesize(DubLine(2, 0, 24_000, "أيوه، سمعت."), dir, out)
        assertEquals(1_000, readSpeechWav(out).samples.first().toInt())
    }

    @Test(timeout = 60_000) fun aSpeakerNeverEndsUpWithTwoVoicesWhenTheQuotaRunsOutMidway() = runBlocking<Unit> {
        val dir = temp.newFolder("shared")
        val out = temp.newFile("shared.wav")
        var status = 200
        val resume = DubResume(dir)
        val (session, api, lines) = session(resume, mutableListOf(), speakers = sharedSpeakers()) { status }
        val fallback = FakeFallback()
        // The male speaker's first line is spoken by Gemini; then the quota ends on line 2 (the other speaker).
        session.synthesize(api, options, lines[0], out, fallback)
        status = 429
        // Line 3 is the same male speaker, so the render that already used his Gemini voice has to start over.
        assertThrows(com.ahcrazy.video2.data.dubbing.SpeakerReassigned::class.java) {
            runBlocking { session.synthesize(api, options, lines[1], out, fallback) }
        }
        fallback.lines.clear()
        // Second pass: every line of both speakers uses the backup voice, starting from the first one.
        lines.forEach { session.synthesize(api, options, it, out, fallback) }
        assertEquals(listOf(1, 2, 3), fallback.lines)
        // A restart keeps them on the backup voice without asking Gemini again.
        val again = mutableListOf<Request>()
        val (second, api2, lines2) = session(DubResume(dir), again, speakers = sharedSpeakers()) { 429 }
        second.startRender()
        val none = FakeFallback()
        lines2.forEach { second.synthesize(api2, options, it, out, none) }
        assertTrue(again.isEmpty())
        assertTrue(none.lines.isEmpty())
    }

    @Test(timeout = 60_000) fun aNewRoundKeepsSpeakersOnTheBackupVoiceWhenMostOfTheirLinesAreAlreadyDoneThere() = runBlocking<Unit> {
        val dir = temp.newFolder("stay")
        val out = temp.newFile("stay.wav")
        val (first, api, lines) = session(DubResume(dir), mutableListOf(), speakers = sharedSpeakers()) { 429 }
        val fallback = FakeFallback()
        // Gemini is out from the start: both speakers move, and the backup voice speaks line 1 (male) and line 2 (female).
        first.synthesize(api, options, lines[0], out, fallback)
        first.synthesize(api, options, lines[1], out, fallback)
        // New round with Gemini available again: the male speaker has 1 of his 2 lines on the backup voice, so he stays there.
        val requests = mutableListOf<Request>()
        val (second, api2, lines2) = session(DubResume(dir), requests, speakers = sharedSpeakers()) { 200 }
        second.startRender(options)
        val none = FakeFallback()
        second.synthesize(api2, options, lines2[2], out, none)
        assertEquals(listOf(3), none.lines)
        assertTrue(requests.isEmpty())
    }

    @Test(timeout = 60_000) fun aNewRoundGoesBackToGeminiForASpeakerWhoseLinesAreMostlyNotDoneOnTheBackupVoice() = runBlocking<Unit> {
        val dir = temp.newFolder("back")
        val out = temp.newFile("back.wav")
        val one = GeminiDirection(listOf(GeminiCharacter(1, GeminiRegister.MASCULINE, geminiPresets.first { it.register == GeminiRegister.MASCULINE })),
            mapOf(1 to GeminiMatch(1, false), 2 to GeminiMatch(1, false), 3 to GeminiMatch(1, false)), emptyMap())
        val (first, api, lines) = session(DubResume(dir), mutableListOf(), speakers = one) { 429 }
        first.synthesize(api, options, lines[0], out, FakeFallback()) // only 1 of his 3 lines is spoken by the backup voice
        val requests = mutableListOf<Request>()
        val (second, api2, lines2) = session(DubResume(dir), requests, speakers = one) { 200 }
        second.startRender(options)
        val none = FakeFallback()
        second.synthesize(api2, options, lines2[1], out, none)
        assertTrue(none.lines.isEmpty())
        assertEquals(1, requests.size)
    }

    @Test(timeout = 60_000) fun waitingForGeminiRetriesTheSameLineWithoutSwitchingVoices() = runBlocking<Unit> {
        var status = 429
        var clock = System.currentTimeMillis()
        val pool = GeminiKeyPool(listOf("only"), wallClock = { clock })
        val (session, api, lines) = session(DubResume(temp.newFolder("wait")), mutableListOf(), pool = pool) { status }
        val fallback = FakeFallback()
        val waits = mutableListOf<Int>()
        // The daily quota resets while we wait: the parked key becomes usable again.
        val wait = com.ahcrazy.video2.data.dubbing.GeminiQuotaWait { minutes -> waits += minutes; status = 200; clock += 3L * 24 * 3_600_000; minutes * 60_000L }
        val waiting = options.copy(quotaMode = com.ahcrazy.video2.core.dubbing.QuotaMode.WAIT, quotaWaitMinutes = 15)
        val got = kotlinx.coroutines.withTimeout(30_000) { session.synthesize(api, waiting, lines[0], temp.newFile(), fallback, wait) }
        assertEquals(SpeechPcmHint.GEMINI_PCM16, got)
        assertEquals(listOf(15), waits)
        assertFalse(fallback.active)
        assertTrue(fallback.lines.isEmpty())
    }

    @Test(timeout = 60_000) fun waitingStopsWithTheLimitErrorAfterTheMaximumTotalWait() = runBlocking<Unit> {
        val (session, api, lines) = session(DubResume(temp.newFolder("cap")), mutableListOf()) { 429 }
        val fallback = FakeFallback()
        var calls = 0
        val wait = com.ahcrazy.video2.data.dubbing.GeminiQuotaWait { calls++; 4L * 60 * 60_000L }
        val waiting = options.copy(quotaMode = com.ahcrazy.video2.core.dubbing.QuotaMode.WAIT, quotaWaitMinutes = 120)
        val failure = runCatching { session.synthesize(api, waiting, lines[0], temp.newFile(), fallback, wait) }.exceptionOrNull() as DubFailure
        assertEquals(DubIssue.GEMINI_LIMIT, failure.issue)
        assertEquals(2, calls)
        assertFalse(fallback.active)
    }

    @Test(timeout = 60_000) fun theChainKeepsASpeakerOnTheEngineThatSpokeBeforeAndRemembersTheName() = runBlocking<Unit> {
        val out = temp.newFile("pref.wav")
        val groq = ScriptedVoice({ true }, 1_111)
        val edge = ScriptedVoice({ true }, 3_333)
        val chain = com.ahcrazy.video2.data.dubbing.ChainedSpeechFallback(groq, edge)
        val line = DubLine(1, 0, 24_000, "أيوه")
        val dir = direction(listOf(GeminiRegister.MASCULINE))
        chain.synthesize(line, dir, out)
        assertEquals("first", chain.lastEngine)
        chain.prefer("Edge")
        chain.synthesize(line, dir, out)
        assertEquals("Edge", chain.lastEngine)
        assertEquals(listOf(1), edge.lines)
        assertEquals(listOf(1), groq.lines)
    }

    @Test fun theCheckpointStoreDropsTheLongestUntouchedVideosFirstWhenItGrowsTooLarge() {
        val root = temp.newFolder("store")
        fun video(name: String, bytes: Int, age: Long) = File(root, name).apply {
            mkdirs()
            File(this, "take-x.wav").apply { writeBytes(ByteArray(bytes)); setLastModified(System.currentTimeMillis() - age) }
        }
        val old = video("old", 600, 5_000_000)
        val mid = video("mid", 600, 3_000_000)
        val fresh = video("fresh", 600, 1_000)
        DubResume.pruneStore(root, maxBytes = 1_300, force = true)
        assertFalse(old.exists())
        assertTrue(mid.exists() && fresh.exists())
    }

    @Test fun theVideoThatIsBeingOpenedIsNeverTheOneDropped() {
        val root = temp.newFolder("store")
        fun video(name: String, age: Long) = File(root, name).apply {
            mkdirs()
            File(this, "take-x.wav").apply { writeBytes(ByteArray(600)); setLastModified(System.currentTimeMillis() - age) }
        }
        val opened = video("opened", 5_000_000)
        val mid = video("mid", 3_000_000)
        val fresh = video("fresh", 1_000)
        DubResume.pruneStore(root, maxBytes = 1_300, force = true, keep = opened)
        assertTrue(opened.exists() && fresh.exists())
        assertFalse(mid.exists())
    }

    @Test fun quotaWaitStepsStayInsideTheAllowedChoices() {
        assertEquals(60, com.ahcrazy.video2.core.dubbing.stepQuotaWait(30, up = true))
        assertEquals(5, com.ahcrazy.video2.core.dubbing.stepQuotaWait(5, up = false))
        assertEquals(120, com.ahcrazy.video2.core.dubbing.stepQuotaWait(120, up = true))
        assertEquals(com.ahcrazy.video2.core.dubbing.QuotaMode.SWITCH, com.ahcrazy.video2.core.dubbing.quotaModeOf("junk"))
    }

    private fun reply(request: Request, status: Int, json: String, vararg headers: Pair<String, String>) =
        Response.Builder().protocol(Protocol.HTTP_1_1).request(request).code(status).message("fixture")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.body(json.toResponseBody()).build()

    private fun geminiWav(): ByteArray = Companion.wav(24_000)

    companion object {
        /** Mono 16-bit PCM WAV with six identical samples of the given value (as a rate-24k WAV). */
        fun wav(value: Int, rate: Int = 24_000): ByteArray {
            val body = ByteArray(12).also { b -> repeat(6) { i -> b[i * 2] = (value and 0xff).toByte(); b[i * 2 + 1] = (value shr 8).toByte() } }
            return monoPcm16Header(rate, 12) + body
        }
    }
}
