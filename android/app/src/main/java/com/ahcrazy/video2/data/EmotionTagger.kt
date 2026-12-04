package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.dubbing.pcm16Wav
import com.ahcrazy.video2.data.offline.decodeLocalPcmBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** What SenseVoice heard in one clip: [emotion] is its upper-case label (HAPPY, SAD...), [event] a sound event (Laughter, Cry...). */
internal data class SenseHeard(val emotion: String?, val event: String?, val clean: String, val raw: String) {
    /** The dubbing tone that matches [emotion] (the names of GeminiTone / TextAnalysis); blank for neutral or unmatched ones. */
    val tone: String get() = EmotionTagger.toneOf(emotion)
}

/**
 * Optional emotion detection with SenseVoice (SiliconFlow `FunAudioLLM/SenseVoiceSmall`). Per subtitle line the audio
 * window is sent and the emotion label is stored in [SubCue.tone]; translation then gets it as a hint and the dub as its
 * delivery style. It only runs when a SiliconFlow key is saved, and any failure silently leaves the lines as they were.
 *
 * SiliconFlow's docs only promise `{"text": "..."}`; whether emotion tags survive in that text is checked by the in-app test.
 */
internal object EmotionTagger {
    const val KEY_ID = "siliconflow"
    const val MODEL = "FunAudioLLM/SenseVoiceSmall"
    private const val MAX_CUES = 400
    private const val PARALLEL = 4
    private const val GIVE_UP_AFTER_FAILURES = 8
    private const val RATE = 16_000
    /** Hosts in the order tried: the international site first, the China site for keys made there. */
    private val hosts = listOf("https://api.siliconflow.com/v1", "https://api.siliconflow.cn/v1")

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    private val emotionTag = Regex("<\\|(HAPPY|SAD|ANGRY|NEUTRAL|FEARFUL|DISGUSTED|SURPRISED)\\|>", RegexOption.IGNORE_CASE)
    private val eventTag = Regex("<\\|(BGM|Speech|Applause|Laughter|Cry|Sneeze|Breath|Cough)\\|>", RegexOption.IGNORE_CASE)
    private val anyTag = Regex("<\\|[^|>]{1,24}\\|>")
    /** The emoji FunASR's rich_transcription_postprocess puts in place of the tags, in case the service already applied it. */
    private val emojiEmotion = mapOf("😊" to "HAPPY", "😔" to "SAD", "😡" to "ANGRY", "😰" to "FEARFUL", "🤢" to "DISGUSTED", "😮" to "SURPRISED")
    private val emojiEvent = mapOf("🎼" to "BGM", "👏" to "Applause", "😀" to "Laughter", "😭" to "Cry", "🤧" to "Sneeze", "😷" to "Cough")

    fun toneOf(emotion: String?): String = when (emotion?.uppercase()) {
        "HAPPY" -> "happy"
        "SAD" -> "sad"
        "ANGRY" -> "angry"
        "FEARFUL" -> "afraid"
        "SURPRISED" -> "surprised"
        else -> "" // NEUTRAL, DISGUSTED (no matching dub tone) and anything unknown
    }

    /** Reads the tags (or the emoji form) out of the text SenseVoice returned. */
    fun parse(raw: String): SenseHeard {
        val emotion = emotionTag.find(raw)?.groupValues?.get(1)?.uppercase()
            ?: emojiEmotion.entries.firstOrNull { raw.contains(it.key) }?.value
        val event = eventTag.find(raw)?.groupValues?.get(1)
            ?: emojiEvent.entries.firstOrNull { raw.contains(it.key) }?.value
        var clean = anyTag.replace(raw, "")
        (emojiEmotion.keys + emojiEvent.keys).forEach { clean = clean.replace(it, "") }
        return SenseHeard(emotion, event, clean.trim(), raw)
    }

    private val rested = ConcurrentHashMap<String, Long>()

    /** One request: the audio [wav] to SenseVoice, trying each saved key; returns the raw `text`, or throws with a short reason. */
    fun transcribe(keys: List<String>, wav: ByteArray): String {
        val now = System.currentTimeMillis()
        val ordered = keys.distinct().sortedBy { if ((rested[it] ?: 0L) > now) 1 else 0 }
        var failure = "no key"
        for (key in ordered) {
            for (host in hosts) {
                val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("model", MODEL)
                    .addFormDataPart("file", "clip.wav", wav.toRequestBody("audio/wav".toMediaType())).build()
                val req = Request.Builder().url("$host/audio/transcriptions").header("Authorization", "Bearer $key").post(body).build()
                val (code, text) = try { http.newCall(req).execute().use { it.code to it.body?.string().orEmpty() } }
                catch (e: java.io.IOException) { failure = "network"; continue }
                when {
                    code in 200..299 -> return runCatching { JSONObject(text).getString("text") }.getOrElse { throw IllegalStateException("bad reply") }
                    code == 401 || code == 403 -> { failure = "HTTP $code"; continue } // maybe a key of the other site
                    code == 429 -> { rested[key] = System.currentTimeMillis() + 60_000L; failure = "HTTP 429"; break }
                    else -> { failure = "HTTP $code ${text.take(80)}"; break }
                }
            }
        }
        throw IllegalStateException(failure)
    }

    /** The 16 kHz PCM window of [fromSec]..[toSec] as a WAV, or null when it holds too little audio. */
    private fun clip(pcm: File, fromSec: Double, toSec: Double): ByteArray? {
        val from = (fromSec.coerceAtLeast(0.0) * RATE).toLong()
        val count = ((toSec - fromSec) * RATE).toInt().coerceIn(0, 25 * RATE)
        if (count < RATE / 2) return null
        val samples = com.ahcrazy.video2.core.dubbing.readPcm16(pcm, from, count)
        if (samples.size < RATE / 2) return null
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, s -> bytes[2 * i] = (s.toInt() and 0xff).toByte(); bytes[2 * i + 1] = (s.toInt() shr 8).toByte() }
        return pcm16Wav(bytes, RATE)
    }

    class Outcome(val cues: List<SubCue>, val tagged: Int, val tried: Int, val completed: Boolean, val sample: String)

    /**
     * Fills the blank [SubCue.tone] of [cues] with what SenseVoice hears in the video's audio. Never throws except for
     * cancellation: a video it cannot decode, a rejected key or no network returns the cues unchanged.
     */
    suspend fun annotate(video: File, cues: List<SubCue>, keys: List<String>, cacheDir: File,
                         progress: (done: Int, total: Int) -> Unit = { _, _ -> }): Outcome {
        val unchanged = Outcome(cues, 0, 0, false, "")
        if (keys.isEmpty() || cues.isEmpty()) return unchanged
        val pcm = File.createTempFile("kadr-emotion-", ".pcm", cacheDir)
        return try {
            val ctx = kotlinx.coroutines.currentCoroutineContext()
            try { decodeLocalPcmBounded(video, pcm, 4 * 3600, { ctx.ensureActive() }) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { DiagLog.log("emotion", "audio not readable, skipped", e); return unchanged }
            val todo = cues.filter { it.tone.isBlank() && it.endSec - it.startSec >= 0.6 }.take(MAX_CUES)
            val heard = ConcurrentHashMap<Int, SenseHeard>()
            val failures = AtomicInteger()
            val done = AtomicInteger()
            val sample = java.util.concurrent.atomic.AtomicReference("")
            val gate = Semaphore(PARALLEL)
            coroutineScope {
                todo.map { cue ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            ensureActive()
                            if (failures.get() >= GIVE_UP_AFTER_FAILURES) return@withPermit
                            val wav = clip(pcm, cue.startSec - 0.1, cue.endSec + 0.1) ?: return@withPermit
                            try {
                                val raw = transcribe(keys, wav)
                                sample.compareAndSet("", raw.take(120))
                                failures.set(0)
                                heard[cue.index] = parse(raw)
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (e: Exception) {
                                if (failures.incrementAndGet() == GIVE_UP_AFTER_FAILURES) DiagLog.log("emotion", "giving up", e)
                            }
                            progress(done.incrementAndGet(), todo.size)
                        }
                    }
                }.awaitAll()
            }
            val out = cues.map { c -> heard[c.index]?.tone?.takeIf { it.isNotBlank() }?.let { c.copy(tone = it) } ?: c }
            val tagged = out.indices.count { out[it].tone != cues[it].tone }
            val completed = failures.get() < GIVE_UP_AFTER_FAILURES && heard.isNotEmpty()
            val counts = heard.values.groupingBy { it.emotion ?: "none" }.eachCount()
            DiagLog.log("emotion", "SenseVoice: ${heard.size}/${todo.size} lines answered, $tagged tagged $counts, first reply: ${sample.get()}")
            Outcome(out, tagged, todo.size, completed, sample.get())
        } finally { pcm.delete() }
    }

    /** For the in-app test: the first seconds of [file] sent as one clip; returns a short report for the user. */
    fun diagnose(file: File, keys: List<String>, cacheDir: File): String {
        val pcm = File.createTempFile("kadr-emotion-test-", ".pcm", cacheDir)
        try {
            try { decodeLocalPcmBounded(file, pcm, 4 * 3600, {}, headSeconds = 20) }
            catch (e: Exception) { return "ما قدرناش نقرا صوت الملف ده (${e.javaClass.simpleName})." }
            val wav = clip(pcm, 0.0, 20.0) ?: return "الملف قصير جداً أو من غير صوت."
            val raw = try { transcribe(keys, wav) } catch (e: Exception) { return "الطلب فشل: ${e.message?.take(120)}" }
            val h = parse(raw)
            return buildString {
                append("الرد الخام من SiliconFlow:\n").append(raw.take(300).ifBlank { "(فاضي)" }).append("\n\n")
                append("المشاعر المكتشفة: ").append(h.emotion ?: "ولا واحدة").append(" → نبرة الدبلجة: ").append(toneOf(h.emotion).ifBlank { "طبيعية" })
                h.event?.let { append("\nحدث صوتي: ").append(it) }
                if (h.emotion == null && h.event == null) append("\n\nملحوظة: مفيش أي وسم مشاعر في الرد. يبقى الخدمة بترجّع النص بس، والميزة مش هتأثر على الدبلجة.")
            }
        } finally { pcm.delete() }
    }
}
