package com.ahcrazy.video2

import com.ahcrazy.video2.data.dubbing.GeminiDubConfig
import com.ahcrazy.video2.data.dubbing.GeminiLiveEngine
import com.ahcrazy.video2.data.dubbing.LiveFailure
import com.ahcrazy.video2.data.dubbing.LiveProblem
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

/** Gemini's live models as a reading voice, against a scripted server that talks Google's WebSocket messages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiLiveVoiceTest {
    private val line = "إنت رايح فين دلوقتي؟ استناني خمس دقايق"
    private val pcm = ByteArray(24_000) { (it % 50).toByte() }

    /** What the server does with one session: refuse the handshake, end it, or say something. */
    private sealed interface Act {
        class Refuse(val status: Int) : Act
        class Close(val code: Int, val reason: String) : Act
        class Say(val heard: String, val transcriptLast: Boolean = false, val ending: String = "\"turnComplete\":true") : Act
        object Silent : Act
    }

    private inner class Server(private val script: (Int) -> Act) : WebSocket.Factory {
        val requests = mutableListOf<Request>()
        val setups = mutableListOf<JSONObject>()
        val texts = mutableListOf<String>()
        var closedPolitely = 0

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val act = script(requests.size)
            requests += request
            val answer = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("x")
            val socket = object : WebSocket {
                override fun request() = request
                override fun queueSize() = 0L
                override fun cancel() {}
                override fun close(code: Int, reason: String?): Boolean { closedPolitely++; return true }
                override fun send(bytes: ByteString) = false
                override fun send(text: String): Boolean {
                    val json = JSONObject(text)
                    fun tell(message: String) = listener.onMessage(this, message.encodeUtf8())
                    json.optJSONObject("setup")?.let {
                        setups += it
                        if (act is Act.Close) listener.onClosing(this, act.code, act.reason) else tell("""{"setupComplete":{}}""")
                    }
                    json.optJSONObject("realtimeInput")?.let { input ->
                        texts += input.getString("text")
                        if (act is Act.Say) {
                            val transcript = """{"serverContent":{"outputTranscription":{"text":"${act.heard}"}}}"""
                            val half = Base64.getEncoder().encodeToString(pcm.copyOf(pcm.size / 2))
                            if (!act.transcriptLast) tell(transcript)
                            repeat(2) { tell("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$half"}}]}}}""") }
                            tell("""{"serverContent":{${act.ending}}}""")
                            if (act.transcriptLast) tell(transcript)
                        }
                    }
                    return true
                }
            }
            if (act is Act.Refuse) listener.onFailure(socket, java.net.ProtocolException("refused"), answer.code(act.status).build())
            else listener.onOpen(socket, answer.code(101).build())
            return socket
        }
    }

    private fun keys(n: Int) = (1..n).map { GeminiDubConfig.from("key$it")!! }
    private fun engine(keys: List<GeminiDubConfig>, models: List<String>, server: Server, timeoutMs: Long = 5_000L, now: () -> Long = System::currentTimeMillis) =
        GeminiLiveEngine(keys, models, server, timeoutMs = timeoutMs, graceMs = 20L, now = now)
    private fun key(r: Request) = r.header("x-goog-api-key")
    private fun problem(block: suspend () -> Unit): LiveProblem = runBlocking {
        try { block(); throw AssertionError("expected a failure") } catch (e: LiveFailure) { e.problem }
    }

    @Test fun aLineThatWasReadComesBackAsAWavInTheAskedVoice() = runBlocking<Unit> {
        val server = Server { Act.Say(line) }
        val wav = engine(keys(1), listOf("gemini-4-live"), server).speak("Charon", line, "tense and angry")
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(44 + pcm.size, wav.size)
        val setup = server.setups.single()
        assertEquals("models/gemini-4-live", setup.getString("model"))
        assertEquals("Charon", setup.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig")
            .getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
        assertTrue(setup.toString().contains("tense and angry"))
        assertTrue(setup.has("outputAudioTranscription"))
        assertEquals("⟦$line⟧", server.texts.single())
        // The key is in the header only, never in the address.
        assertEquals("key1", key(server.requests.single()))
        assertNull(server.requests.single().url.query)
        assertEquals(1, server.closedPolitely)
    }

    @Test fun aTranscriptThatArrivesAfterTheEndIsWaitedFor() = runBlocking<Unit> {
        val server = Server { Act.Say(line, transcriptLast = true, ending = "\"generationComplete\":true") }
        assertEquals(44 + pcm.size, engine(keys(1), listOf("gemini-4-live"), server).speak("Kore", line, "").size)
    }

    @Test fun anAnswerInsteadOfAReadingIsAskedAgainAndNeverUsed() = runBlocking<Unit> {
        val server = Server { n -> Act.Say(if (n == 0) "أنا رايح الشغل، وإنت؟" else line) }
        engine(keys(2), listOf("gemini-4-live"), server).speak("Kore", line, "")
        assertEquals(listOf("key1", "key2"), server.requests.map(::key))

        val stubborn = Server { Act.Say("أنا رايح الشغل، وإنت؟") }
        assertEquals(LiveProblem.NOT_READ, problem { engine(keys(2), listOf("gemini-4-live"), stubborn).speak("Kore", line, "") })
        assertEquals(3, stubborn.requests.size)
    }

    @Test fun aLimitedKeyRestsAMinuteAndTheOthersCarryOn() = runBlocking<Unit> {
        var now = 1_000L
        val server = Server { n -> if (n == 0) Act.Close(1011, "RESOURCE_EXHAUSTED: quota") else Act.Say(line) }
        val engine = engine(keys(2), listOf("gemini-4-live"), server, now = { now })
        repeat(3) { engine.speak("Kore", line, "") }
        assertEquals(listOf("key1", "key2", "key2", "key2"), server.requests.map(::key))
        now += 61_000L
        repeat(2) { engine.speak("Kore", line, "") }
        assertTrue("key1" in server.requests.drop(4).map(::key))
    }

    @Test fun anUnknownModelMovesToTheNextOneAtOnce() = runBlocking<Unit> {
        val server = Server { n -> if (n == 0) Act.Close(1008, "models/gemini-4-live is not found") else Act.Say(line) }
        val engine = engine(keys(1), listOf("gemini-4-live", "gemini-3.8-live"), server)
        repeat(2) { engine.speak("Kore", line, "") }
        assertEquals(listOf("models/gemini-4-live", "models/gemini-3.8-live", "models/gemini-3.8-live"), server.setups.map { it.getString("model") })
    }

    @Test fun afterThreeUnreadLinesTheEngineRestsAndFailsWithoutAsking() {
        var now = 1_000L
        val server = Server { Act.Say("كلام تاني خالص مالوش علاقة") }
        val engine = engine(keys(1), listOf("gemini-4-live"), server, now = { now })
        repeat(3) { problem { engine.speak("Kore", line, "") } }
        val asked = server.requests.size
        assertEquals(9, asked)
        problem { engine.speak("Kore", line, "") }
        assertEquals("no request while it rests", asked, server.requests.size)
        now += 10 * 60_000L
        problem { engine.speak("Kore", line, "") }
        assertTrue(server.requests.size > asked)
    }

    @Test fun aRejectedKeyASilentServerAndARefusedHandshakeAreToldApart() {
        assertEquals(LiveProblem.KEY, problem { engine(keys(1), listOf("gemini-4-live"), Server { Act.Refuse(403) }).speak("Kore", line, "") })
        assertEquals(LiveProblem.QUOTA, problem { engine(keys(1), listOf("gemini-4-live"), Server { Act.Refuse(429) }).speak("Kore", line, "") })
        assertEquals(LiveProblem.MODEL, problem { engine(keys(1), listOf("gemini-4-live"), Server { Act.Refuse(404) }).speak("Kore", line, "") })
        assertEquals(LiveProblem.TIMEOUT, problem {
            engine(keys(1), listOf("gemini-4-live"), Server { Act.Silent }, timeoutMs = 50L).speak("Kore", line, "")
        })
        assertFalse(GeminiLiveEngine.closed(1011, "Internal error").problem == LiveProblem.MODEL)
    }
}
