package com.ahcrazy.video2.data.dubbing

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.groqSpeechText
import com.ahcrazy.video2.core.dubbing.isMostlyArabic
import com.ahcrazy.video2.core.dubbing.pcmToWav
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/*
 * Microsoft Edge "read aloud" neural voices over its WebSocket. This is an unofficial endpoint: it needs no key,
 * but Microsoft can change it at any time, so it is only the last fallback and every failure is handled quietly.
 */
private const val EDGE_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
private const val EDGE_VERSION = "143.0.3650.75"
private const val EDGE_URL = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
private const val EDGE_FORMAT = "audio-24khz-48kbitrate-mono-mp3"
private const val EDGE_TIMEOUT_MS = 20_000L
private const val EDGE_ATTEMPTS = 2

internal val edgeHttp by lazy {
    OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).pingInterval(0, TimeUnit.SECONDS).build()
}

/** The anti-abuse token Microsoft expects: SHA-256 of the current Windows file time (rounded to 5 minutes) and the client token. */
internal fun edgeSecMsGec(nowMs: Long): String {
    var ticks = nowMs / 1000 + 11_644_473_600L
    ticks -= ticks % 300
    ticks *= 10_000_000L
    return MessageDigest.getInstance("SHA-256").digest("$ticks$EDGE_TOKEN".toByteArray(Charsets.US_ASCII))
        .joinToString("") { "%02X".format(it) }
}

internal data class EdgeVoice(val name: String, val pitchHz: Int)

private val edgeArabic = GeminiRegister.entries.associateWith { reg ->
    if (reg == GeminiRegister.FEMININE) listOf("ar-EG-SalmaNeural") else listOf("ar-EG-ShakirNeural")
}
/** Extra Arabic voices (Saudi, Gulf, Levant) for the third speaker onward, so a crowded scene is not only pitch-shifted copies of one voice. */
private val edgeArabicExtra = GeminiRegister.entries.associateWith { reg ->
    if (reg == GeminiRegister.FEMININE) listOf("ar-SA-ZariyahNeural", "ar-AE-FatimaNeural", "ar-JO-SanaNeural", "ar-KW-NouraNeural", "ar-LB-LaylaNeural", "ar-QA-AmalNeural", "ar-EG-SalmaNeural")
    else listOf("ar-SA-HamedNeural", "ar-AE-HamdanNeural", "ar-JO-TaimNeural", "ar-KW-FahedNeural", "ar-LB-RamiNeural", "ar-QA-MoazNeural", "ar-EG-ShakirNeural")
}
private val edgeEnglishFeminine = listOf("en-US-AriaNeural", "en-US-JennyNeural", "en-US-MichelleNeural")
private val edgeEnglishMasculine = listOf("en-US-GuyNeural", "en-US-ChristopherNeural", "en-US-EricNeural")
private val pitchSteps = intArrayOf(0, -18, 14, -30, 28)

/**
 * Same casting as Gemini and Groq: male stays male and female stays female. Egyptian Arabic has one voice per gender, so
 * further speakers of the same gender get that voice at a different pitch to stay apart; a speaker keeps its voice all file.
 */
internal fun edgeVoiceFor(direction: GeminiDirection, cue: Int, arabic: Boolean): EdgeVoice {
    val speaker = direction.matches.getValue(cue).speaker
    val character = direction.cast.first { it.id == speaker }
    val feminine = character.preset.register == GeminiRegister.FEMININE
    val sameRegister = direction.cast.filter { (it.preset.register == GeminiRegister.FEMININE) == feminine }.map { it.id }.sorted()
    val index = sameRegister.indexOf(speaker).coerceAtLeast(0)
    return if (arabic) {
        // First two speakers of a gender: the Egyptian voice (second one pitched). Further ones alternate with a Saudi voice.
        if (index < 2) EdgeVoice(edgeArabic.getValue(character.preset.register).first(), pitchSteps[index])
        else {
            val extra = edgeArabicExtra.getValue(character.preset.register)
            val k = index - 2
            EdgeVoice(extra[k % extra.size], pitchSteps[(k / extra.size * 2) % pitchSteps.size])
        }
    } else {
        val voices = if (feminine) edgeEnglishFeminine else edgeEnglishMasculine
        EdgeVoice(voices[index % voices.size], pitchSteps[(index / voices.size) % pitchSteps.size])
    }
}

/** A language the Edge fallback can speak: its locale and a female and a male voice list. */
internal class EdgeLang(val locale: String, val feminine: List<String>, val masculine: List<String>)

private fun lang(locale: String, f: String, m: String) = EdgeLang(locale, listOf(f), listOf(m))
internal val edgeLanguages: Map<String, EdgeLang> = mapOf(
    "fr" to lang("fr-FR", "fr-FR-DeniseNeural", "fr-FR-HenriNeural"),
    "es" to lang("es-ES", "es-ES-ElviraNeural", "es-ES-AlvaroNeural"),
    "de" to lang("de-DE", "de-DE-KatjaNeural", "de-DE-ConradNeural"),
    "it" to lang("it-IT", "it-IT-ElsaNeural", "it-IT-DiegoNeural"),
    "pt" to lang("pt-BR", "pt-BR-FranciscaNeural", "pt-BR-AntonioNeural"),
    "tr" to lang("tr-TR", "tr-TR-EmelNeural", "tr-TR-AhmetNeural"),
    "ru" to lang("ru-RU", "ru-RU-SvetlanaNeural", "ru-RU-DmitryNeural"),
    "hi" to lang("hi-IN", "hi-IN-SwaraNeural", "hi-IN-MadhurNeural"),
    "ja" to lang("ja-JP", "ja-JP-NanamiNeural", "ja-JP-KeitaNeural"),
    "ko" to lang("ko-KR", "ko-KR-SunHiNeural", "ko-KR-InJoonNeural"),
    "zh" to lang("zh-CN", "zh-CN-XiaoxiaoNeural", "zh-CN-YunxiNeural"),
    "id" to lang("id-ID", "id-ID-GadisNeural", "id-ID-ArdiNeural"),
    "fa" to lang("fa-IR", "fa-IR-DilaraNeural", "fa-IR-FaridNeural"),
    "ur" to lang("ur-PK", "ur-PK-UzmaNeural", "ur-PK-AsadNeural"),
)

private val latinHints = mapOf(
    "fr" to setOf("le", "la", "les", "des", "est", "une", "que", "pas", "vous", "nous", "je", "il", "et", "dans", "pour"),
    "es" to setOf("el", "los", "las", "una", "que", "por", "con", "para", "es", "no", "se", "su", "pero", "como", "yo"),
    "de" to setOf("der", "die", "das", "und", "ist", "nicht", "ich", "sie", "ein", "eine", "zu", "mit", "auf", "den", "wir"),
    "it" to setOf("il", "che", "di", "una", "non", "per", "sono", "con", "della", "gli", "questo", "ma", "anche", "io", "mi"),
    "pt" to setOf("os", "uma", "que", "não", "para", "com", "você", "é", "eu", "mas", "como", "do", "da", "em", "isso"),
    "tr" to setOf("bir", "ve", "bu", "için", "ne", "ben", "sen", "değil", "çok", "var", "ama", "ile", "mi", "da", "de"),
    "id" to setOf("yang", "dan", "ini", "itu", "tidak", "saya", "dengan", "untuk", "ada", "dari", "kamu", "akan", "di", "ke", "apa"),
    "en" to setOf("the", "and", "is", "you", "that", "it", "of", "to", "in", "this", "what", "are", "i", "we", "have"),
)

/**
 * Guesses the language of a line to speak: by script first (Arabic, Cyrillic, Devanagari, CJK, Hangul, Kana), then, for Latin text,
 * by common words. Returns an [edgeLanguages] key, "ar" for Arabic script, or "en" when nothing clearly matches.
 */
internal fun edgeLanguageOf(text: String): String {
    val letters = text.filter { it.isLetter() }
    if (letters.isEmpty()) return "en"
    fun share(range: (Char) -> Boolean) = letters.count(range) * 2 >= letters.length
    return when {
        isMostlyArabic(text) -> when {
            text.any { it in "پچژگ" } -> "fa"
            text.any { it in "ٹڈڑںے" } -> "ur"
            else -> "ar"
        }
        share { it in '\u0400'..'\u04FF' } -> "ru"
        share { it in '\u0900'..'\u097F' } -> "hi"
        share { it in '\uAC00'..'\uD7AF' } -> "ko"
        letters.any { it in '\u3040'..'\u30FF' } -> "ja"
        share { it in '\u4E00'..'\u9FFF' } -> "zh"
        else -> {
            val words = text.lowercase().split(Regex("[^\\p{L}']+")).filter { it.isNotEmpty() }
            val scores = latinHints.mapValues { (_, hints) -> words.count { it in hints } }
            val best = scores.maxByOrNull { it.value }
            if (best == null || best.value < 2) "en" else best.key
        }
    }
}

/** Same casting as [edgeVoiceFor] for a language other than Arabic or English: gender kept, same-gender speakers differ in pitch. */
internal fun edgeVoiceForLanguage(direction: GeminiDirection, cue: Int, language: EdgeLang): EdgeVoice {
    val speaker = direction.matches.getValue(cue).speaker
    val character = direction.cast.first { it.id == speaker }
    val feminine = character.preset.register == GeminiRegister.FEMININE
    val sameRegister = direction.cast.filter { (it.preset.register == GeminiRegister.FEMININE) == feminine }.map { it.id }.sorted()
    val index = sameRegister.indexOf(speaker).coerceAtLeast(0)
    val voices = if (feminine) language.feminine else language.masculine
    return EdgeVoice(voices[index % voices.size], pitchSteps[(index / voices.size) % pitchSteps.size])
}

internal fun xmlEscape(text: String) = buildString {
    for (c in text) when (c) { '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&apos;"); else -> append(c) }
}

/** How a delivery tone changes a voice, as relative SSML prosody: pitch in Hz, speed and loudness in percent. */
internal data class ToneProsody(val pitchHz: Int, val ratePct: Int, val volumePct: Int)

internal fun GeminiTone.prosody(): ToneProsody? = when (this) {
    GeminiTone.NATURAL -> null
    GeminiTone.QUESTIONING -> ToneProsody(8, 0, 0)
    GeminiTone.WARM -> ToneProsody(-4, -5, 0)
    GeminiTone.HAPPY -> ToneProsody(10, 6, 5)
    GeminiTone.EXCITED -> ToneProsody(14, 10, 10)
    GeminiTone.SURPRISED -> ToneProsody(16, 4, 5)
    GeminiTone.SAD -> ToneProsody(-12, -14, -12)
    GeminiTone.ANGRY -> ToneProsody(6, 6, 15)
    GeminiTone.AFRAID -> ToneProsody(8, 8, -8)
    GeminiTone.WHISPERED -> ToneProsody(0, -8, -40)
    GeminiTone.URGENT -> ToneProsody(4, 16, 8)
    GeminiTone.SARCASTIC -> ToneProsody(-6, -6, 0)
}

internal fun signedPct(v: Int) = (if (v >= 0) "+" else "") + "$v%"

internal fun edgeSsml(voice: EdgeVoice, text: String, language: String, tone: GeminiTone? = null): String {
    val delta = tone?.prosody()
    val pitch = (voice.pitchHz + (delta?.pitchHz ?: 0)).let { (if (it >= 0) "+" else "") + "${it}Hz" }
    val rate = signedPct(delta?.ratePct ?: 0)
    val volume = signedPct(delta?.volumePct ?: 0)
    return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='$language'>" +
        "<voice name='Microsoft Server Speech Text to Speech Voice (${voice.name.substringBeforeLast('-')}, ${voice.name.substringAfterLast('-')})'>" +
        "<prosody pitch='$pitch' rate='$rate' volume='$volume'>${xmlEscape(text)}</prosody></voice></speak>"
}

private fun edgeTimestamp(): String = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
    .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

/** Splits an Edge binary frame: 2-byte header length, text headers, then audio. Returns the audio bytes of "Path:audio" frames. */
internal fun edgeAudioPayload(frame: ByteArray): ByteArray? {
    if (frame.size < 2) return null
    val headerLength = ((frame[0].toInt() and 0xff) shl 8) or (frame[1].toInt() and 0xff)
    if (headerLength + 2 > frame.size) return null
    val headers = String(frame, 2, headerLength, Charsets.UTF_8)
    if (!headers.contains("Path:audio")) return null
    return frame.copyOfRange(2 + headerLength, frame.size)
}

internal class EdgeTtsEngine(private val cacheDir: File, private val http: OkHttpClient = edgeHttp,
                             private val clock: () -> Long = System::currentTimeMillis) {
    private var skewMs = 0L

    /** Writes one 24 kHz mono WAV for [text]. */
    suspend fun synthesize(voice: EdgeVoice, text: String, language: String, line: Int, output: File, tone: GeminiTone? = null) {
        if (text.isBlank()) throw DubFailure(DubIssue.SYNTHESIS, line)
        var last: Throwable? = null
        repeat(EDGE_ATTEMPTS) { attempt ->
            currentCoroutineContext().ensureActive()
            try {
                val mp3 = withTimeout(EDGE_TIMEOUT_MS) { fetchMp3(voice, text, language, tone) }
                val wav = withContext(Dispatchers.IO) { mp3ToWav(mp3, cacheDir) }
                output.writeBytes(wav)
                return
            } catch (e: CancellationException) { if (e is kotlinx.coroutines.TimeoutCancellationException) last = e else throw e }
            catch (e: Throwable) { last = e }
            delay(800L * (attempt + 1))
        }
        throw DubFailure(DubIssue.SYNTHESIS, line).also { it.initCause(last) }
    }

    private suspend fun fetchMp3(voice: EdgeVoice, text: String, language: String, tone: GeminiTone?): ByteArray = suspendCancellableCoroutine { cont ->
        val id = UUID.randomUUID().toString().replace("-", "")
        val url = "$EDGE_URL?TrustedClientToken=$EDGE_TOKEN&Sec-MS-GEC=${edgeSecMsGec(clock() + skewMs)}" +
            "&Sec-MS-GEC-Version=1-$EDGE_VERSION&ConnectionId=$id"
        val request = Request.Builder().url(url)
            .header("Pragma", "no-cache").header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=${UUID.randomUUID().toString().replace("-", "").uppercase()};")
            .build()
        val audio = ByteArrayOutputStream()
        var done = false
        fun finish(block: () -> Unit) { synchronized(audio) { if (!done) { done = true; block() } } }
        val socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val ts = edgeTimestamp()
                webSocket.send("X-Timestamp:$ts\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n" +
                    "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"}," +
                    "\"outputFormat\":\"$EDGE_FORMAT\"}}}}\r\n")
                webSocket.send("X-RequestId:$id\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:${ts}Z\r\nPath:ssml\r\n\r\n" + edgeSsml(voice, text, language, tone))
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end")) {
                    webSocket.close(1000, null)
                    finish { if (audio.size() > 0) cont.resume(audio.toByteArray()) else cont.resumeWithException(DubFailure(DubIssue.SYNTHESIS)) }
                }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                edgeAudioPayload(bytes.toByteArray())?.let { synchronized(audio) { audio.write(it) } }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // A rejected handshake (403) usually means our clock is off: learn the offset from the server's Date header.
                response?.header("Date")?.let { d ->
                    runCatching { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(d)?.time }.getOrNull()
                        ?.let { server -> skewMs = server - clock() }
                }
                finish { cont.resumeWithException(t) }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish { if (audio.size() > 0) cont.resume(audio.toByteArray()) else cont.resumeWithException(DubFailure(DubIssue.SYNTHESIS)) }
            }
        })
        cont.invokeOnCancellation { socket.cancel() }
    }
}

/** Decodes MP3 bytes with the phone's own decoder and returns a canonical 24 kHz mono 16-bit WAV. */
internal fun mp3ToWav(mp3: ByteArray, cacheDir: File): ByteArray {
    val file = File.createTempFile("edge", ".mp3", cacheDir)
    try {
        file.writeBytes(mp3)
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?: throw DubFailure(DubIssue.AUDIO_FORMAT)
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        val pcm = ByteArrayOutputStream()
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) { codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0); extractor.advance() }
                    }
                }
                when (val out = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let {
                        rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    else -> if (out >= 0) {
                        val buffer = codec.getOutputBuffer(out)!!
                        val bytes = ByteArray(info.size)
                        buffer.position(info.offset); buffer.get(bytes)
                        pcm.write(bytes)
                        codec.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally { runCatching { codec.stop() }; codec.release(); extractor.release() }
        val raw = pcm.toByteArray()
        val frames = raw.size / 2 / channels.coerceAtLeast(1)
        if (frames < 100) throw DubFailure(DubIssue.AUDIO_FORMAT)
        val view = java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val mono = ShortArray(frames) { i -> var sum = 0; repeat(channels) { sum += view.getShort((i * channels + it) * 2).toInt() }; (sum / channels).toShort() }
        return pcmToWav(DUB_SAMPLE_RATE, resampleLinear(mono, rate, DUB_SAMPLE_RATE))
    }
    finally { file.delete() }
}

internal fun resampleLinear(input: ShortArray, from: Int, to: Int): ShortArray {
    if (from == to || input.isEmpty()) return input
    val size = (input.size.toLong() * to / from).toInt().coerceAtLeast(1)
    return ShortArray(size) { i ->
        val pos = i.toDouble() * from / to
        val a = pos.toInt().coerceAtMost(input.size - 1)
        val b = (a + 1).coerceAtMost(input.size - 1)
        val frac = pos - a
        (input[a] * (1 - frac) + input[b] * frac).toInt().toShort()
    }
}

/** Last-resort speech when Gemini (and Groq, when set up) cannot speak a line. Keeps the male/female casting. */
internal class EdgeSpeechFallback(private val engine: EdgeTtsEngine, private val onSwitch: suspend () -> Unit = {}) : GeminiSpeechFallback {
    override var active: Boolean = false
        private set

    override suspend fun activate() {
        if (active) return
        active = true
        onSwitch()
    }

    override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
        val text = groqSpeechText(line.text)
        val code = edgeLanguageOf(text)
        val other = edgeLanguages[code]
        when {
            other != null -> engine.synthesize(edgeVoiceForLanguage(direction, line.number, other), text, other.locale, line.number, output, toneOf(direction, line))
            else -> {
                val arabic = code == "ar"
                engine.synthesize(edgeVoiceFor(direction, line.number, arabic), text, if (arabic) "ar-EG" else "en-US", line.number, output, toneOf(direction, line))
            }
        }
        return SpeechPcmHint.HEADER
    }
}

/** The delivery tone the analysis heard for this line (null when unknown), so the backup voice can follow it. */
internal fun toneOf(direction: GeminiDirection, line: DubLine): GeminiTone? = direction.performance[line.number]?.tone

/** Why an engine could not speak a line, in a few words: the issue name, or the root cause (e.g. "ProtocolException: ... 403"). */
internal fun describeEngineFailure(e: Throwable): String {
    val root = generateSequence(e) { it.cause }.last()
    val head = (e as? DubFailure)?.issue?.name
    val tail = if (root === e && head != null) null else "${root.javaClass.simpleName}: ${root.message.orEmpty().take(90)}"
    return listOfNotNull(head, tail).joinToString(" / ").ifBlank { root.javaClass.simpleName }
}

/** Every engine failed on one line; [message] says why for each of them. */
internal class EngineChainFailure(message: String) : Exception(message)

/**
 * Tries [live] (Gemini's live voices, when they passed their check), [first] (Groq Orpheus), then [last] (Edge), then [device] (the phone's own voice, no network, no quota) so a
 * line is only left unspoken when all of them fail. After an engine fails it is skipped for a few minutes so each line
 * doesn't wait for it again. The reasons of the latest failure of each engine are kept in [notes].
 */
internal class ChainedSpeechFallback(private val first: GeminiSpeechFallback?, private val last: GeminiSpeechFallback,
                                     private val validate: (File, SpeechPcmHint) -> Unit = { file, hint -> readSpeechWav(file, hint) },
                                     private val now: () -> Long = System::currentTimeMillis,
                                     var device: GeminiSpeechFallback? = null,
                                     /** The downloaded offline voices; tried after Edge, or before it when [offlineFirst]. */
                                     private val offline: GeminiSpeechFallback? = null,
                                     private val offlineFirst: Boolean = false,
                                     /** Only the offline voices (and the phone's own voice) speak: no cloud backup at all. */
                                     private val offlineOnly: Boolean = false,
                                     /** Gemini's live voices (free, no daily limit): the same voices the cast uses, so they go before every other backup. It rests by itself. */
                                     private val live: GeminiSpeechFallback? = null) : GeminiSpeechFallback {
    private var skipFirstUntil = 0L
    private var skipLastUntil = 0L
    private var preferred: String? = null
    private val failures = linkedMapOf<String, String>()
    override val active: Boolean get() = live?.active == true || first?.active == true || last.active || device?.active == true || offline?.active == true
    override var lastEngine: String? = null
        private set

    /** Latest failure reason per engine ("Groq", "Edge", "Phone"). */
    val notes: Map<String, String> get() = synchronized(failures) { failures.toMap() }

    override suspend fun activate() { (live ?: first ?: last).activate() }

    /** Asks for one engine to be tried first (a speaker keeps the engine that spoke their earlier lines); the others stay as backups. */
    override fun prefer(engine: String?) {
        preferred = engine?.takeIf { it == EDGE || it == PHONE || it == OFFLINE || it == LIVE }
        first?.prefer(if (preferred == null) engine else null)
    }

    private suspend fun attempt(name: String, engine: GeminiSpeechFallback, line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint? {
        engine.activate()
        return try {
            val hint = engine.synthesize(line, direction, output)
            // A file the pipeline cannot read counts as a failure of that engine, so the next one speaks the line.
            validate(output, hint)
            hint
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { synchronized(failures) { failures[name] = describeEngineFailure(e) }; null }
    }

    override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
        val phone = device
        val order = buildList {
            if (offline != null && offlineOnly) { add(OFFLINE); if (phone != null) add(PHONE); return@buildList }
            if (live != null) add(LIVE)
            if (first != null) add(FIRST)
            if (offline != null && offlineFirst) add(OFFLINE)
            add(EDGE)
            if (offline != null && !offlineFirst) add(OFFLINE)
            if (phone != null) add(PHONE)
        }
            .let { all -> preferred?.takeIf { it in all }?.let { p -> listOf(p) + (all - p) } ?: all }
        for (step in order) when (step) {
            LIVE -> if (live != null) attempt(LIVE, live, line, direction, output)?.let { lastEngine = LIVE; return it }
            FIRST -> if (first != null && now() >= skipFirstUntil) {
                attempt("Groq", first, line, direction, output)?.let { lastEngine = first.lastEngine ?: FIRST; return it }
                skipFirstUntil = now() + SKIP_MS
            }
            OFFLINE -> if (offline != null) attempt(OFFLINE, offline, line, direction, output)?.let { lastEngine = OFFLINE; return it }
            EDGE -> if ((phone == null && offline == null) || now() >= skipLastUntil) {
                attempt("Edge", last, line, direction, output)?.let { lastEngine = EDGE; return it }
                if (phone != null || offline != null) skipLastUntil = now() + SKIP_MS
            }
            PHONE -> if (phone != null) attempt("Phone", phone, line, direction, output)?.let { lastEngine = PHONE; return it }
        }
        throw EngineChainFailure(notes.entries.joinToString("; ") { "${it.key}: ${it.value}" }.ifBlank { "no engine" })
    }

    private companion object {
        const val SKIP_MS = 5 * 60_000L
        const val FIRST = "first"; const val EDGE = "Edge"; const val PHONE = "Phone"; const val OFFLINE = "Offline"
        const val LIVE = "GeminiLive"
    }
}
