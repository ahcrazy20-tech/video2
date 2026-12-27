package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.LiveReading
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.groqSpeechText
import com.ahcrazy.video2.data.AppSettings
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.ExtraModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/** Why a live session gave no usable line. [KEY] and [QUOTA] rest the key, [MODEL] moves to the next model, the others just try again. */
internal enum class LiveProblem { KEY, QUOTA, MODEL, NETWORK, TIMEOUT, NOT_READ }

internal class LiveFailure(val problem: LiveProblem, message: String) : Exception(message)

/**
 * Reads one dub line per session with Gemini's live models over their WebSocket (see [LiveReading] for why the answer is checked).
 * One session per line, so nothing said before can turn the next line into a conversation. Keys take turns; a limited key rests a
 * minute. After [STRIKES] lines in a row that no try could read, the engine moves to the next model, and after the last one it rests
 * for ten minutes and fails at once, so the next backup voice speaks without waiting for it.
 */
internal class GeminiLiveEngine(
    private val configs: List<GeminiDubConfig>,
    private val models: List<String>,
    private val http: WebSocket.Factory = geminiDubHttp,
    private val tries: Int = 3,
    private val timeoutMs: Long = 40_000L,
    /** How long the transcript may come after the voice has ended. */
    private val graceMs: Long = 1_500L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val keyRest = LongArray(configs.size)
    private var nextKey = 0
    private var model = 0
    private var strikes = 0
    private var restUntil = 0L

    /** The answer of one session: 16-bit mono sound at [rate] and the server's transcript of it. */
    private class Reply(val pcm: ByteArray, val rate: Int, val heard: String)

    private sealed interface Event {
        object Open : Event
        class Message(val json: String) : Event
        class Ended(val failure: LiveFailure) : Event
    }

    /** A 24 kHz mono WAV of [voice] reading [text]. Throws the last [LiveFailure] when no try read it. */
    suspend fun speak(voice: String, text: String, style: String): ByteArray {
        if (text.isBlank()) throw LiveFailure(LiveProblem.NOT_READ, "empty line")
        if (now() < restUntil) throw LiveFailure(LiveProblem.NOT_READ, "resting after ${STRIKES * models.size} unread lines")
        var last: LiveFailure? = null
        for (attempt in 1..tries) {
            currentCoroutineContext().ensureActive()
            val key = freeKey() ?: break
            val id = models.getOrNull(model) ?: break
            try {
                val reply = withTimeoutOrNull(timeoutMs) { session(configs[key], id, voice, text, style) }
                    ?: throw LiveFailure(LiveProblem.TIMEOUT, "no answer within ${timeoutMs / 1000} s")
                if (reply.pcm.size < MIN_BYTES || !LiveReading.matches(text, reply.heard))
                    throw LiveFailure(LiveProblem.NOT_READ, if (reply.heard.isBlank()) "no transcript" else "the voice said something else")
                strikes = 0
                return pcm16Wav(reply.pcm, reply.rate)
            } catch (e: LiveFailure) {
                last = e
                when (e.problem) {
                    LiveProblem.QUOTA -> keyRest[key] = now() + QUOTA_REST_MS
                    LiveProblem.KEY -> keyRest[key] = now() + KEY_REST_MS
                    LiveProblem.MODEL -> if (model < models.lastIndex) nextModel(e) else break
                    else -> {}
                }
            }
        }
        val failure = last ?: LiveFailure(LiveProblem.QUOTA, "every key rests")
        if (++strikes >= STRIKES || failure.problem == LiveProblem.MODEL) {
            if (model < models.lastIndex) nextModel(failure)
            else {
                restUntil = now() + ENGINE_REST_MS
                model = 0
                strikes = 0
                DiagLog.log("dub", "live voice rests ${ENGINE_REST_MS / 60_000} min: ${failure.problem} ${failure.message}")
            }
        }
        throw failure
    }

    private fun nextModel(why: LiveFailure) {
        DiagLog.log("dub", "live voice: ${models[model]} left for ${models[model + 1]}: ${why.problem} ${why.message}")
        model++
        strikes = 0
    }

    /** Keys take turns (their limits are counted per project and minute); null while all of them rest. */
    private fun freeKey(): Int? {
        for (i in configs.indices) {
            val k = (nextKey + i) % configs.size
            if (keyRest[k] <= now()) { nextKey = (k + 1) % configs.size; return k }
        }
        return null
    }

    private suspend fun session(config: GeminiDubConfig, model: String, voice: String, text: String, style: String): Reply {
        val inbox = Channel<Event>(Channel.UNLIMITED)
        val socket = http.newWebSocket(config.liveRequest(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { inbox.trySend(Event.Open) }
            override fun onMessage(webSocket: WebSocket, text: String) { inbox.trySend(Event.Message(text)) }
            // Google sends its JSON in binary frames.
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { inbox.trySend(Event.Message(bytes.utf8())) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                inbox.trySend(Event.Ended(closed(code, reason)))
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                inbox.trySend(Event.Ended(refused(response?.code, t)))
            }
        })
        val pcm = ByteArrayOutputStream()
        val heard = StringBuilder()
        var rate = DUB_SAMPLE_RATE
        var spoken = false // the turn is over; the transcript may still be on its way (Google promises no order between the two)
        try {
            while (true) {
                val event = if (spoken) withTimeoutOrNull(graceMs) { inbox.receive() } ?: break else inbox.receive()
                when (event) {
                    Event.Open -> socket.send(LiveReading.setup(model, voice, style))
                    is Event.Ended -> if (spoken) break else throw event.failure
                    is Event.Message -> {
                        val json = runCatching { JSONObject(event.json) }.getOrNull() ?: continue
                        if (json.has("setupComplete")) { socket.send(LiveReading.turn(text, model, style)); continue }
                        val content = json.optJSONObject("serverContent") ?: continue
                        content.optJSONObject("modelTurn")?.optJSONArray("parts").geminiObjects().forEach { part ->
                            val data = part.optJSONObject("inlineData") ?: return@forEach
                            RATE.find(data.optString("mimeType"))?.groupValues?.get(1)?.toIntOrNull()?.let { rate = it }
                            val bytes = runCatching { Base64.getDecoder().decode(data.optString("data")) }.getOrNull() ?: return@forEach
                            if (pcm.size() + bytes.size > MAX_BYTES) throw LiveFailure(LiveProblem.NOT_READ, "far too much speech for one line")
                            pcm.write(bytes)
                        }
                        content.optJSONObject("outputTranscription")?.optString("text")?.let(heard::append)
                        // "generationComplete" comes as soon as the sound is all made; "turnComplete" waits until it would have been played.
                        if (content.optBoolean("turnComplete") || (pcm.size() > 0 &&
                                (content.optBoolean("generationComplete") || "IDLE" in content.optString("interactionStatus")))) spoken = true
                    }
                }
                if (spoken && LiveReading.matches(text, heard.toString())) break
            }
            return Reply(pcm.toByteArray(), rate, heard.toString())
        } finally {
            // A finished session is closed politely so it stops counting as an open one; anything else is dropped at once.
            if (!spoken || !socket.close(1000, null)) socket.cancel()
        }
    }

    internal companion object {
        const val STRIKES = 3
        private const val QUOTA_REST_MS = 60_000L
        private const val KEY_REST_MS = 15 * 60_000L
        private const val ENGINE_REST_MS = 10 * 60_000L
        /** A tenth of a second at 24 kHz: less is not a spoken line. */
        private const val MIN_BYTES = DUB_SAMPLE_RATE / 5
        private const val MAX_BYTES = DUB_SAMPLE_RATE * 2 * 60
        private val RATE = Regex("rate=([0-9]{4,6})")
        private val quotaWords = listOf("quota", "RESOURCE_EXHAUSTED", "rate limit", "exhausted", "concurrent")
        private val keyWords = listOf("API key", "API_KEY", "permission", "unauthenticated", "credential")

        /** The handshake was refused (HTTP status) or the connection broke (no status). Google's text is only sorted, never kept. */
        fun refused(status: Int?, cause: Throwable?): LiveFailure = when (status) {
            null, 101 -> LiveFailure(LiveProblem.NETWORK, cause?.javaClass?.simpleName ?: "connection lost")
            400, 401, 403 -> LiveFailure(LiveProblem.KEY, "HTTP $status")
            404 -> LiveFailure(LiveProblem.MODEL, "HTTP 404")
            429 -> LiveFailure(LiveProblem.QUOTA, "HTTP 429")
            else -> LiveFailure(LiveProblem.NETWORK, "HTTP $status")
        }

        /** The server ended the session before the line was read. 1007 = a setup it does not accept, 1008 = policy (key or unknown model), 1011 = its side. */
        fun closed(code: Int, reason: String): LiveFailure {
            val problem = when {
                quotaWords.any { reason.contains(it, ignoreCase = true) } -> LiveProblem.QUOTA
                keyWords.any { reason.contains(it, ignoreCase = true) } -> LiveProblem.KEY
                code == 1007 || code == 1008 -> LiveProblem.MODEL
                else -> LiveProblem.NETWORK
            }
            return LiveFailure(problem, "closed $code")
        }
    }
}

/** The live voices as a backup engine: each speaker keeps the Gemini voice the cast gave them, so nobody changes voice kind or gender. */
internal class GeminiLiveSpeechFallback(private val engine: GeminiLiveEngine, private val onSwitch: suspend () -> Unit = {}) : GeminiSpeechFallback {
    override var active: Boolean = false
        private set

    override suspend fun activate() {
        if (active) return
        active = true
        onSwitch()
    }

    override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
        val wav = try { engine.speak(direction.voiceFor(line.number).name, groqSpeechText(line.text), toneOf(direction, line)?.style.orEmpty()) }
            catch (e: CancellationException) { throw e }
            catch (e: LiveFailure) { throw DubFailure(DubIssue.SYNTHESIS, line.number).also { it.initCause(e) } }
        output.writeBytes(wav)
        return SpeechPcmHint.HEADER
    }
}

/**
 * The live backup voice for a dub, or null when it is switched off or no live model has read a real Arabic line correctly on this
 * phone's keys yet ([ExtraModels] checks that by itself every day).
 */
internal suspend fun loadLiveSpeechFallback(settings: AppSettings, onSwitch: suspend () -> Unit = {}): GeminiSpeechFallback? {
    if (!settings.geminiLiveVoice.first()) return null
    val models = LiveReading.MODELS.filter(ExtraModels::isVerified)
    if (models.isEmpty()) return null
    val keys = try { loadGeminiDubKeys(settings).configs } catch (e: DubFailure) { return null }
    return GeminiLiveSpeechFallback(GeminiLiveEngine(keys, models), onSwitch)
}
