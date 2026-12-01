package com.ahcrazy.video2.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.ahcrazy.video2.core.model.DubbedInfo
import com.ahcrazy.video2.core.model.DubbingProvider
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.HttpRetry
import com.ahcrazy.video2.core.net.HttpStatusException
import com.ahcrazy.video2.core.util.SrtCodec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Who speaks a line, and what that person sounds like (so we can give each one a different voice). */
data class Speaker(val id: String, val gender: String, val age: String)

/** A run of consecutive cues spoken in one TTS call (≤2 speakers for Gemini multi-speaker). */
data class DubChunk(val index: Int, val cues: List<SubCue>, val speakerOf: List<String>) {
    val start: Double get() = cues.first().startSec
    val end: Double get() = cues.last().endSec
    val speakers: List<String> get() = speakerOf.distinct()
}

class DubException(msg: String) : Exception(msg)

/**
 * AI dubbing: speakers → distinct voices → synthesis (Gemini multi-speaker, Groq Orpheus as the free
 * second provider) → fit each line to its original time slot → mix over the ducked original audio.
 *
 * Everything lands in `<dubsDir>/<videoId>/work/` chunk by chunk, so a retry after a rate limit or a
 * crash reuses the lines that already exist instead of paying for them twice.
 */
class DubbingEngine(private val library: LibraryStore, private val settings: AppSettings) {
    private val http = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
    private val chat = ChatClient()

    companion object {
        const val SR = 24_000
        private val GEMINI_TTS_MODELS = listOf("gemini-2.5-flash-preview-tts", "gemini-3.1-flash-tts-preview")
        private val GEMINI_MALE = listOf("Orus", "Puck", "Charon", "Fenrir", "Iapetus", "Algenib", "Umbriel")
        private val GEMINI_FEMALE = listOf("Kore", "Leda", "Aoede", "Zephyr", "Autonoe", "Callirrhoe", "Despina")
        private val ORPHEUS_AR_MALE = listOf("abdullah", "fahad", "sultan")
        private val ORPHEUS_AR_FEMALE = listOf("lulwa", "noura", "aisha")
        private val ORPHEUS_EN_MALE = listOf("troy", "austin", "daniel")
        private val ORPHEUS_EN_FEMALE = listOf("hannah", "diana", "autumn")
    }

    /** True when at least one AI voice provider has a key (otherwise the caller uses on-device TTS). */
    fun available(provider: DubbingProvider): Boolean = when (provider) {
        DubbingProvider.GEMINI_TTS -> settings.hasKey("gemini")
        DubbingProvider.GROQ_ORPHEUS -> settings.hasKey("groq")
        DubbingProvider.AUTO -> settings.hasKey("gemini") || settings.hasKey("groq")
        else -> false
    }

    fun dub(video: SavedVideo, target: SubLang, provider: DubbingProvider, multiSpeaker: Boolean, fit: Boolean,
            bgVolume: Float, onStep: (Float, String) -> Unit): Boolean {
        val srt = video.subtitleFiles["target"]?.let(::File)?.takeIf { it.exists() }
            ?: video.subtitleFiles["orig"]?.let(::File)?.takeIf { it.exists() } ?: return false
        val cues = SrtCodec.parse(srt).filter { it.original.isNotBlank() }
        if (cues.isEmpty()) return false
        val outDir = File(library.dubsDir, video.id).apply { mkdirs() }
        val work = File(outDir, "work").apply { mkdirs() }

        // 1) who speaks each line
        onStep(0.02f, "تحليل المتحدثين…")
        val (speakers, speakerOfCue) = analyzeSpeakers(cues, multiSpeaker, work, File(video.localPath))

        // 2) voices: one distinct voice per speaker, per provider
        val useGemini = provider == DubbingProvider.GEMINI_TTS || (provider == DubbingProvider.AUTO && settings.hasKey("gemini"))
        val useGroq = provider == DubbingProvider.GROQ_ORPHEUS || (provider == DubbingProvider.AUTO && settings.hasKey("groq"))
        if (!useGemini && !useGroq) throw DubException("محتاج مفتاح Gemini أو Groq من الإعدادات")
        val geminiVoice = assignVoices(speakers, GEMINI_MALE, GEMINI_FEMALE)
        val arabic = target == SubLang.AR
        val groqVoice = assignVoices(speakers, if (arabic) ORPHEUS_AR_MALE else ORPHEUS_EN_MALE, if (arabic) ORPHEUS_AR_FEMALE else ORPHEUS_EN_FEMALE)

        // 3) chunks: Gemini may use 2 speakers per call; Groq is one voice per call
        val chunks = buildChunks(cues, speakerOfCue, maxSpeakers = if (useGemini) 2 else 1, maxChars = if (useGemini) 450 else 190)
        val chunkFiles = ArrayList<File?>()
        val usedProviders = HashSet<String>()
        chunks.forEachIndexed { i, ch ->
            onStep(0.08f + 0.62f * i / chunks.size, "توليد الصوت ${i + 1}/${chunks.size}")
            val f = File(work, "chunk-%05d.pcm".format(i))
            if (f.exists() && f.length() > 0) { chunkFiles += f; return@forEachIndexed }
            var pcm: ShortArray? = null
            var err: Exception? = null
            if (useGemini) {
                try { pcm = geminiTts(ch, geminiVoice, arabic); usedProviders += "gemini" }
                catch (e: Exception) { err = e }
            }
            if (pcm == null && useGroq) {
                try { pcm = groqTts(ch, groqVoice, arabic); usedProviders += "groq" }
                catch (e: Exception) { err = e }
            }
            if (pcm == null) {
                // A hole is better than a dead job; but if nothing worked at all, say why.
                if (chunkFiles.none { it != null } && i >= 2) throw DubException("فشل توليد الصوت: ${err?.message?.take(160)}")
                chunkFiles += null
            } else { Pcm.writePcm(f, pcm); chunkFiles += f }
        }
        if (chunkFiles.none { it != null }) throw DubException("فشل توليد الصوت — جرب مزود تاني أو راجع المفتاح/الحد اليومي")

        // 4) fit each chunk into its slot and lay it on a timeline file
        onStep(0.72f, "ضبط التوقيت…")
        val totalSec = (cues.maxOf { it.endSec } + 2.0)
        val timeline = File(work, "timeline.pcm")
        RandomAccessFile(timeline, "rw").use { raf ->
            raf.setLength(0); raf.setLength((totalSec * SR).toLong() * 2)
            var cursor = 0.0
            chunks.forEachIndexed { i, ch ->
                val f = chunkFiles[i] ?: return@forEachIndexed
                var pcm = Pcm.trimSilence(Pcm.readPcm(f))
                if (pcm.isEmpty()) return@forEachIndexed
                val dur = pcm.size.toDouble() / SR
                val nextStart = chunks.getOrNull(i + 1)?.start ?: (totalSec - 0.2)
                val slotStart = max(ch.start, cursor)
                val fitLen = max(0.3, ch.end - slotStart)
                val allowed = max(fitLen, nextStart - slotStart - 0.05)
                if (fit) {
                    var targetLen = dur
                    if (dur > allowed) targetLen = allowed
                    else if (dur > fitLen) targetLen = max(fitLen, dur / 1.25)
                    val factor = (dur / targetLen).coerceIn(1.0, 1.6)
                    if (factor > 1.03) pcm = Pcm.stretch(pcm, factor)
                }
                val buf = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                pcm.forEach { buf.putShort(it) }
                raf.seek((slotStart * SR).toLong() * 2)
                raf.write(buf.array())
                cursor = slotStart + pcm.size.toDouble() / SR
            }
        }

        // 5) mix with the original (ducked) → final wav
        onStep(0.85f, "دمج مع الصوت الأصلي…")
        val merged = File(outDir, "dub.wav")
        val mixed = runCatching { mixWithOriginal(File(video.localPath), timeline, merged, bgVolume) }.getOrDefault(false)
        if (!mixed) Pcm.timelineToWav(timeline, merged)
        File(work, "timeline.pcm").delete()

        val voiceSummary = speakers.joinToString(", ") { "${it.id}:${geminiVoice[it.id] ?: groqVoice[it.id]}" }
        library.update(video.copy(dubbedAudioPath = merged.absolutePath,
            dubbedInfo = DubbedInfo(usedProviders.joinToString("+").ifEmpty { "device" }, voiceSummary, target.code,
                System.currentTimeMillis(), cues.maxOf { it.endSec })))
        work.deleteRecursively()
        onStep(1f, "تمت الدبلجة")
        return true
    }

    // ───────────────────────── speakers ─────────────────────────

    /**
     * Text-based diarization: Gemini (or any configured chat provider) reads the dialogue and says who
     * speaks each line and whether they sound male/female/child. Fails soft to a single narrator.
     * (It infers speakers from the words; it does not listen to the audio.)
     */
    private fun analyzeSpeakers(cues: List<SubCue>, multi: Boolean, work: File, video: File): Pair<List<Speaker>, Map<Int, String>> {
        val single = listOf(Speaker("S1", "male", "adult")) to cues.associate { it.index to "S1" }
        if (!multi) return single
        val cache = File(work, "speakers.json")
        runCatching {
            if (cache.exists()) return parseSpeakers(cache.readText(), cues) ?: error("bad cache")
        }
        // Best: Gemini LISTENS to the audio, so gender/identity come from the voices themselves.
        if (settings.hasKey("gemini")) {
            val heard = runCatching { analyzeSpeakersAudio(cues, video, work) }.getOrNull()
            if (heard != null) { cache.writeText(serializeSpeakers(heard.first, heard.second)); return heard }
        }
        // Fallback: infer from the dialogue text only.
        val providerId = listOf("gemini", "groq", "cerebras", "openrouter").firstOrNull { settings.hasKey(it) } ?: return single
        val key = settings.getKey(providerId) ?: return single
        val roster = LinkedHashMap<String, Speaker>()
        val assign = HashMap<Int, String>()
        val system = "You label who speaks each subtitle line of a video (diarization by dialogue context). " +
            "Input: JSON {\"known_speakers\":[...],\"lines\":[{\"id\":n,\"text\":\"...\"}]}. Lines are in time order. " +
            "Decide speaker changes from dialogue turns, questions/answers, names, narration vs. dialogue. Use at most 6 speakers " +
            "named S1..S6 and reuse ids from known_speakers. For each speaker give gender (male|female) and age (child|adult|elderly). " +
            "Output ONLY JSON: {\"speakers\":[{\"id\":\"S1\",\"gender\":\"male\",\"age\":\"adult\"}],\"lines\":[{\"id\":n,\"speaker\":\"S1\"}]} covering every id."
        try {
            for (group in cues.chunked(120)) {
                val arr = JSONArray(); group.forEach { arr.put(JSONObject().put("id", it.index).put("text", it.original.take(240))) }
                val known = JSONArray(); roster.values.forEach { known.put(JSONObject().put("id", it.id).put("gender", it.gender).put("age", it.age)) }
                val reply = chat.chat(providerId, key, system, JSONObject().put("known_speakers", known).put("lines", arr).toString(), json = true)
                val o = JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1))
                o.optJSONArray("speakers")?.let { sp -> for (i in 0 until sp.length()) sp.getJSONObject(i).let {
                    roster.getOrPut(it.getString("id")) { Speaker(it.getString("id"), it.optString("gender", "male").lowercase(), it.optString("age", "adult").lowercase()) } } }
                o.optJSONArray("lines")?.let { ls -> for (i in 0 until ls.length()) ls.getJSONObject(i).let { assign[it.getInt("id")] = it.getString("speaker") } }
            }
        } catch (_: Exception) { if (assign.isEmpty()) return single }
        val speakers = roster.values.toList().ifEmpty { return single }
        val map = cues.associate { it.index to (assign[it.index]?.takeIf { s -> s in roster } ?: speakers.first().id) }
        cache.writeText(serializeSpeakers(speakers, map))
        return speakers to map
    }

    private fun serializeSpeakers(speakers: List<Speaker>, map: Map<Int, String>) =
        JSONObject().put("speakers", JSONArray().also { a -> speakers.forEach { a.put(JSONObject().put("id", it.id).put("gender", it.gender).put("age", it.age)) } })
            .put("map", JSONObject().also { m -> map.forEach { (k, v) -> m.put(k.toString(), v) } }).toString()

    /**
     * Audio diarization with Gemini: the video's audio is cut into ~4 minute windows and sent with the cue
     * list. Gemini hears who speaks each line and whether the voice is male/female/child. Each window gets the
     * roster (with a short voice description) so S1 stays the same person across windows; the final gender
     * of a speaker is the majority vote over all windows. Returns null if the audio can't be read/understood.
     */
    private fun analyzeSpeakersAudio(cues: List<SubCue>, video: File, work: File): Pair<List<Speaker>, Map<Int, String>>? {
        val key = settings.getKey("gemini") ?: return null
        val windows = ArrayList<List<SubCue>>(); var cur = ArrayList<SubCue>()
        cues.forEach { c -> if (cur.isNotEmpty() && c.endSec - cur.first().startSec > 240.0) { windows += cur; cur = ArrayList() }; cur += c }
        if (cur.isNotEmpty()) windows += cur
        val roster = LinkedHashMap<String, Speaker>(); val voiceDesc = HashMap<String, String>()
        val votes = HashMap<String, HashMap<String, Int>>(); val assign = HashMap<Int, String>()
        val system = "You are an expert audio diarization system. LISTEN to the audio clip. For every subtitle line (with its time range " +
            "relative to the clip start) decide which speaker is talking, judging by the VOICE (pitch, timbre, age), not just the words. " +
            "Different people must get different ids (S1, S2, ... max 6); the same person must keep the same id; reuse ids from known_speakers " +
            "when the voice matches. For each speaker give gender (male|female) from the voice, age (child|adult|elderly) and a 5-word voice description. " +
            "Output ONLY JSON: {\"speakers\":[{\"id\":\"S1\",\"gender\":\"male\",\"age\":\"adult\",\"voice\":\"deep calm narrator\"}],\"lines\":[{\"id\":n,\"speaker\":\"S1\"}]} covering every id."
        for ((wi, w) in windows.withIndex()) {
            val t0 = max(0.0, w.first().startSec - 0.5); val t1 = w.last().endSec + 0.5
            val clip = File(work, "diar-$wi.m4a")
            if (!extractAudioWindow(video, t0, t1, clip)) return null
            val lines = JSONArray(); w.forEach { lines.put(JSONObject().put("id", it.index).put("start", Math.round((it.startSec - t0) * 10) / 10.0).put("end", Math.round((it.endSec - t0) * 10) / 10.0).put("text", it.original.take(160))) }
            val known = JSONArray(); roster.values.forEach { known.put(JSONObject().put("id", it.id).put("gender", it.gender).put("voice", voiceDesc[it.id] ?: "")) }
            val prompt = JSONObject().put("known_speakers", known).put("lines", lines).toString()
            val b64 = android.util.Base64.encodeToString(clip.readBytes(), android.util.Base64.NO_WRAP); clip.delete()
            val body = JSONObject().put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                    .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/mp4").put("data", b64)))
                    .put(JSONObject().put("text", prompt)))))
                .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0.1))
            var reply: String? = null
            for (model in listOf("gemini-2.5-flash", "gemini-2.5-flash-lite")) {
                try {
                    val bytes = HttpRetry.run(attempts = 4, label = "Gemini audio") {
                        HttpRetry.bytes(http, Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                            .header("x-goog-api-key", key).post(body.toString().toRequestBody("application/json".toMediaType())).build())
                    }
                    reply = JSONObject(String(bytes)).getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                        .getJSONArray("parts").getJSONObject(0).getString("text"); break
                } catch (_: Exception) { }
            }
            val o = JSONObject((reply ?: return null).let { it.substring(it.indexOf('{'), it.lastIndexOf('}') + 1) })
            o.optJSONArray("speakers")?.let { sp -> for (i in 0 until sp.length()) sp.getJSONObject(i).let { j ->
                val id = j.getString("id")
                roster.getOrPut(id) { Speaker(id, "male", j.optString("age", "adult").lowercase()) }
                voiceDesc[id] = j.optString("voice", voiceDesc[id] ?: "")
                val g = if (j.optString("gender").lowercase().startsWith("f")) "female" else "male"
                votes.getOrPut(id) { HashMap() }.merge(g, 1, Int::plus)
            } }
            o.optJSONArray("lines")?.let { ls -> for (i in 0 until ls.length()) ls.getJSONObject(i).let { assign[it.getInt("id")] = it.getString("speaker") } }
        }
        if (roster.isEmpty() || assign.isEmpty()) return null
        val speakers = roster.values.map { s ->
            val v = votes[s.id]; Speaker(s.id, if ((v?.get("female") ?: 0) > (v?.get("male") ?: 0)) "female" else "male", s.age)
        }
        return speakers to cues.associate { it.index to (assign[it.index]?.takeIf { s -> s in roster } ?: speakers.first().id) }
    }

    /** Cuts [t0,t1] seconds of the audio track into a standalone mp4/aac file (no re-encoding). */
    private fun extractAudioWindow(video: File, t0: Double, t1: Double, out: File): Boolean {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(video.absolutePath)
            var track = -1
            for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
            if (track < 0) return false
            ex.selectTrack(track); ex.seekTo((t0 * 1_000_000).toLong(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val muxer = android.media.MediaMuxer(out.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val mt = muxer.addTrack(ex.getTrackFormat(track)); muxer.start()
            val buf = ByteBuffer.allocate(512 * 1024); val info = MediaCodec.BufferInfo()
            val endUs = (t1 * 1_000_000).toLong(); var base = -1L; var any = false
            while (true) {
                val n = ex.readSampleData(buf, 0); if (n < 0) break
                val t = ex.sampleTime; if (t > endUs) break
                if (base < 0) base = t
                info.offset = 0; info.size = n; info.presentationTimeUs = t - base; info.flags = MediaCodec.BUFFER_FLAG_KEY_FRAME
                muxer.writeSampleData(mt, buf, info); any = true; ex.advance()
            }
            muxer.stop(); muxer.release(); any
        } catch (_: Exception) { false } finally { ex.release() }
    }

    private fun parseSpeakers(text: String, cues: List<SubCue>): Pair<List<Speaker>, Map<Int, String>>? {
        val o = JSONObject(text)
        val sp = o.getJSONArray("speakers"); val m = o.getJSONObject("map")
        val speakers = (0 until sp.length()).map { sp.getJSONObject(it).let { j -> Speaker(j.getString("id"), j.getString("gender"), j.getString("age")) } }
        if (speakers.isEmpty()) return null
        return speakers to cues.associate { it.index to m.optString(it.index.toString(), speakers.first().id) }
    }

    /** Different voice for every speaker; same gender cycles through its list. Children get the lightest voices. */
    private fun assignVoices(speakers: List<Speaker>, male: List<String>, female: List<String>): Map<String, String> {
        var m = 0; var f = 0
        return speakers.associate { s ->
            s.id to if (s.gender.startsWith("f")) female[f++ % female.size] else male[m++ % male.size]
        }
    }

    private fun buildChunks(cues: List<SubCue>, speakerOf: Map<Int, String>, maxSpeakers: Int, maxChars: Int): List<DubChunk> {
        val out = ArrayList<DubChunk>()
        var cur = ArrayList<SubCue>(); var curSp = ArrayList<String>(); var chars = 0
        fun flush() { if (cur.isNotEmpty()) { out += DubChunk(out.size, cur, curSp); cur = ArrayList(); curSp = ArrayList(); chars = 0 } }
        cues.forEach { c ->
            val sp = speakerOf[c.index] ?: "S1"
            val text = c.original.replace("\n", " ")
            val gap = if (cur.isEmpty()) 0.0 else c.startSec - cur.last().endSec
            val tooManySpeakers = (curSp + sp).distinct().size > maxSpeakers
            if (cur.isNotEmpty() && (gap > 0.8 || tooManySpeakers || chars + text.length > maxChars)) flush()
            cur += c; curSp += sp; chars += text.length
        }
        flush()
        return out
    }

    // ───────────────────────── Gemini TTS ─────────────────────────

    /** Single- or two-speaker Gemini TTS for one chunk → 24 kHz mono PCM. */
    private fun geminiTts(ch: DubChunk, voice: Map<String, String>, arabic: Boolean): ShortArray {
        val key = settings.getKey("gemini") ?: throw DubException("مفتاح Gemini غير محفوظ")
        val speakers = ch.speakers
        val style = "Speak like a natural, expressive native human actor — real emotion, human pacing, never robotic."
        val prompt: String; val speechConfig = JSONObject()
        if (speakers.size <= 1) {
            prompt = "$style\n\n" + ch.cues.joinToString(" ") { it.original.replace("\n", " ") }
            speechConfig.put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice[speakers.firstOrNull() ?: "S1"] ?: "Kore")))
        } else {
            prompt = "$style Read this conversation between ${speakers.joinToString(" and ")}:\n" +
                ch.cues.indices.joinToString("\n") { "${ch.speakerOf[it]}: ${ch.cues[it].original.replace("\n", " ")}" }
            speechConfig.put("multiSpeakerVoiceConfig", JSONObject().put("speakerVoiceConfigs", JSONArray().also { a ->
                speakers.forEach { s -> a.put(JSONObject().put("speaker", s).put("voiceConfig",
                    JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice[s] ?: "Kore")))) } }))
        }
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")).put("speechConfig", speechConfig))
        var last: Exception? = null
        for (model in GEMINI_TTS_MODELS) {
            try {
                val bytes = HttpRetry.run(attempts = 4, label = "Gemini TTS") {
                    HttpRetry.bytes(http, Request.Builder()
                        .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                        .header("x-goog-api-key", key)
                        .post(body.toString().toRequestBody("application/json".toMediaType())).build())
                }
                val parts = JSONObject(String(bytes)).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    val b64 = (p.optJSONObject("inlineData") ?: p.optJSONObject("inlineAudio"))?.optString("data")
                    if (!b64.isNullOrEmpty()) return Pcm.fromBytes(android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
                }
                last = DubException("Gemini TTS: لم يصل صوت")
            } catch (e: HttpStatusException) {
                last = e
                if (e.code == 401 || e.code == 403) throw e
            } catch (e: Exception) { last = e }
        }
        throw last ?: DubException("Gemini TTS فشل")
    }

    // ───────────────────────── Groq Orpheus (free) ─────────────────────────

    private fun groqTts(ch: DubChunk, voice: Map<String, String>, arabic: Boolean): ShortArray {
        val key = settings.getKey("groq") ?: throw DubException("مفتاح Groq غير محفوظ")
        val v = voice[ch.speakers.firstOrNull() ?: "S1"] ?: if (arabic) "abdullah" else "troy"
        val model = if (arabic) "canopylabs/orpheus-arabic-saudi" else "canopylabs/orpheus-v1-english"
        val text = ch.cues.joinToString(" ") { it.original.replace("\n", " ") }
        // Orpheus takes short inputs: split on sentence ends, ≤190 chars per call.
        val pieces = ArrayList<String>(); var cur = StringBuilder()
        text.split(Regex("(?<=[.!?؟،,؛])\\s+")).forEach { s ->
            if (cur.isNotEmpty() && cur.length + s.length > 190) { pieces += cur.toString(); cur = StringBuilder() }
            cur.append(if (cur.isEmpty()) "" else " ").append(s)
        }
        if (cur.isNotEmpty()) pieces += cur.toString()
        val all = ArrayList<ShortArray>()
        pieces.forEach { piece ->
            val body = JSONObject().put("model", model).put("voice", v).put("input", piece.take(200)).put("response_format", "wav")
            val bytes = HttpRetry.run(attempts = 4, label = "Groq TTS") {
                HttpRetry.bytes(http, Request.Builder().url("https://api.groq.com/openai/v1/audio/speech")
                    .header("Authorization", "Bearer $key")
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build())
            }
            all += Pcm.parseWav(bytes)
        }
        val total = ShortArray(all.sumOf { it.size }); var o = 0
        all.forEach { System.arraycopy(it, 0, total, o, it.size); o += it.size }
        return total
    }

    // ───────────────────────── mixing ─────────────────────────

    /**
     * Streams the original audio (decoded → mono 24 kHz) and the dub timeline together:
     * original at [bg] volume, ducked further while the dub is speaking, dub on top.
     */
    private fun mixWithOriginal(video: File, timeline: File, out: File, bg: Float): Boolean {
        val ex = MediaExtractor(); ex.setDataSource(video.absolutePath)
        var track = -1
        for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
        if (track < 0) { ex.release(); return false }
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0); codec.start()
        var inRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val res = Pcm.Resampler(inRate, SR)
        val dubIn = java.io.BufferedInputStream(timeline.inputStream(), 1 shl 16)
        val dubBytes = ByteArray(2)
        var env = 0f
        var written = 0L
        BufferedOutputStream(out.outputStream(), 1 shl 16).use { os ->
            os.write(Pcm.wavHeader(0, SR))
            fun emit(orig: Short) {
                val d = if (dubIn.read(dubBytes) == 2) ((dubBytes[1].toInt() shl 8) or (dubBytes[0].toInt() and 0xFF)).toShort() else 0
                val da = abs(d.toInt()) / 32768f
                env = if (da > env) da else env * 0.9998f
                val gain = bg * (1f - 0.65f * min(1f, env * 6f))
                val v = (orig * gain + d).toInt().coerceIn(-32768, 32767)
                os.write(v and 0xFF); os.write((v shr 8) and 0xFF); written += 2
            }
            val info = MediaCodec.BufferInfo(); var inDone = false; var outDone = false
            val tmp = ShortArray(1 shl 16)
            while (!outDone) {
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val b = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(b, 0)
                        if (n < 0) { codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    oi >= 0 -> {
                        val ob = codec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val sb = ob.asShortBuffer()
                        var frames = sb.remaining() / max(1, channels)
                        while (frames > 0) {
                            val n = min(frames, tmp.size)
                            for (f in 0 until n) { var s = 0; for (c in 0 until channels) s += sb.get(); tmp[f] = (s / max(1, channels)).toShort() }
                            res.feed(tmp, n) { emit(it) }
                            frames -= n
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    }
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val nf = codec.outputFormat
                        channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val nr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (nr != inRate) { inRate = nr; res.reset(nr) }
                    }
                }
            }
            // original ended: let the rest of the dub finish on its own
            while (true) { val d = dubIn.read(dubBytes); if (d != 2) break; os.write(dubBytes[0].toInt() and 0xFF); os.write(dubBytes[1].toInt() and 0xFF); written += 2 }
        }
        codec.stop(); codec.release(); ex.release(); dubIn.close()
        Pcm.fixWavHeader(out, written)
        return written > 0
    }
}

/** PCM/WAV helpers + a small WSOLA time-stretcher (speeds speech up without raising pitch). */
object Pcm {
    private const val SR = DubbingEngine.SR

    fun fromBytes(b: ByteArray): ShortArray {
        val sb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(sb.remaining()).also { sb.get(it) }
    }
    fun writePcm(f: File, pcm: ShortArray) {
        val bb = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN); pcm.forEach { bb.putShort(it) }
        f.writeBytes(bb.array())
    }
    fun readPcm(f: File): ShortArray = fromBytes(f.readBytes())

    fun wavHeader(dataLen: Long, sr: Int): ByteArray {
        val bb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt((36 + dataLen).toInt()).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(sr).putInt(sr * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(dataLen.toInt())
        return bb.array()
    }
    fun fixWavHeader(f: File, dataLen: Long) = RandomAccessFile(f, "rw").use { it.seek(0); it.write(wavHeader(dataLen, SR)) }

    fun timelineToWav(timeline: File, out: File) {
        out.outputStream().use { o -> o.write(wavHeader(timeline.length(), SR)); timeline.inputStream().use { it.copyTo(o) } }
    }

    /** Reads a PCM16 WAV (any rate, mono/stereo) → mono 24 kHz. */
    fun parseWav(b: ByteArray): ShortArray {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        var rate = SR; var ch = 1; var pos = 12; var dataStart = 44; var dataLen = b.size - 44
        while (pos + 8 <= b.size) {
            val id = String(b, pos, 4); val len = bb.getInt(pos + 4)
            if (id == "fmt ") { ch = bb.getShort(pos + 10).toInt(); rate = bb.getInt(pos + 12) }
            if (id == "data") { dataStart = pos + 8; dataLen = if (len <= 0 || dataStart + len > b.size) b.size - dataStart else len; break }
            pos += 8 + len + (len and 1)
        }
        val n = dataLen / 2 / max(1, ch)
        val mono = ShortArray(n)
        for (i in 0 until n) { var s = 0; for (c in 0 until ch) s += bb.getShort(dataStart + (i * ch + c) * 2); mono[i] = (s / max(1, ch)).toShort() }
        if (rate == SR) return mono
        val out = ArrayList<Short>(); Resampler(rate, SR).feed(mono, mono.size) { out += it }
        return out.toShortArray()
    }

    fun trimSilence(x: ShortArray, thresh: Int = 350): ShortArray {
        var a = 0; var z = x.size - 1
        while (a < x.size && abs(x[a].toInt()) < thresh) a++
        while (z > a && abs(x[z].toInt()) < thresh) z--
        val pad = SR / 40
        return if (a >= z) ShortArray(0) else x.copyOfRange(max(0, a - pad), min(x.size, z + pad))
    }

    /** Streaming linear resampler to mono [SR]. */
    class Resampler(private var from: Int, private val to: Int) {
        private var pos = 0.0; private var prev = 0
        fun reset(newFrom: Int) { from = newFrom; pos = 0.0 }
        fun feed(inp: ShortArray, n: Int, out: (Short) -> Unit) {
            val step = from.toDouble() / to
            while (true) {
                val idx = Math.floor(pos).toInt()
                if (idx + 1 >= n) break
                val s0 = if (idx < 0) prev else inp[idx].toInt()
                val s1 = inp[idx + 1].toInt()
                val frac = pos - idx
                out((s0 + (s1 - s0) * frac).toInt().toShort())
                pos += step
            }
            pos -= n; if (n > 0) prev = inp[n - 1].toInt()
        }
    }

    /** WSOLA: factor > 1 makes the audio faster/shorter while keeping pitch. */
    fun stretch(x: ShortArray, factor: Double): ShortArray {
        val n = 960; val hs = n / 2; val tol = 120
        if (factor <= 1.02 || x.size < n * 4) return x
        val outLen = (x.size / factor).toInt()
        val out = FloatArray(outLen + n); val norm = FloatArray(outLen + n)
        val win = FloatArray(n) { (0.5 - 0.5 * Math.cos(2 * Math.PI * it / n)).toFloat() }
        var outPos = 0; var k = 0; var prevChosen = 0
        while (outPos < outLen) {
            val target = (k * hs * factor).toInt()
            var chosen = min(target, x.size - n)
            if (k > 0) {
                val ref = prevChosen + hs
                if (ref + n <= x.size) {
                    var best = Double.NEGATIVE_INFINITY
                    var c = max(0, target - tol)
                    while (c <= min(x.size - n, target + tol)) {
                        var dot = 0.0
                        var i = 0
                        while (i < n) { dot += x[c + i].toDouble() * x[ref + i]; i += 4 }
                        if (dot > best) { best = dot; chosen = c }
                        c += 2
                    }
                }
            }
            if (chosen < 0 || chosen + n > x.size) break
            for (i in 0 until n) { out[outPos + i] += win[i] * x[chosen + i]; norm[outPos + i] += win[i] }
            prevChosen = chosen; outPos += hs; k++
        }
        return ShortArray(outLen) { i -> (if (norm[i] > 1e-3f) out[i] / norm[i] else 0f).toInt().coerceIn(-32768, 32767).toShort() }
    }
}
