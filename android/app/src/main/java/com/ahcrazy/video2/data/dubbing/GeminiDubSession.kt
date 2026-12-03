package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.MAX_DUB_SECONDS
import com.ahcrazy.video2.core.dubbing.PitchGender
import com.ahcrazy.video2.core.dubbing.readPcm16
import com.ahcrazy.video2.core.dubbing.GeminiAttribution
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiMatch
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.GeminiPerformance
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiSpeakerTracker
import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.directGeminiCast
import com.ahcrazy.video2.core.dubbing.StoredCue
import com.ahcrazy.video2.core.dubbing.storedDirection
import com.ahcrazy.video2.core.dubbing.geminiScenes
import com.ahcrazy.video2.core.dubbing.geminiSpeakerParts
import com.ahcrazy.video2.core.dubbing.canonicalWav
import com.ahcrazy.video2.core.dubbing.pcmToWav
import com.ahcrazy.video2.core.dubbing.readBatchWav
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import com.ahcrazy.video2.core.dubbing.splitBatchPcm
import com.ahcrazy.video2.core.dubbing.take
import com.ahcrazy.video2.core.dubbing.validateGeminiPlan
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.AppSettings
import com.ahcrazy.video2.data.offline.OfflineFailure
import com.ahcrazy.video2.data.offline.OfflineIssue
import com.ahcrazy.video2.data.offline.SAMPLE_RATE
import com.ahcrazy.video2.data.offline.decodeLocalPcmBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

internal suspend fun loadGeminiDubConfig(settings: AppSettings): GeminiDubConfig = withContext(Dispatchers.IO) {
    val key = try { settings.getKey("gemini") }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { throw DubFailure(DubIssue.GEMINI_KEY_STORAGE) }
        ?: throw DubFailure(DubIssue.GEMINI_SETUP)
    GeminiDubConfig.from(key) ?: throw DubFailure(DubIssue.GEMINI_KEY_FORMAT)
}

/** Every saved Gemini key in order (primary "gemini" first, then the backups), already checked for a safe format. */
internal class GeminiDubKeys(val slots: List<String>, val configs: List<GeminiDubConfig>)

internal suspend fun loadGeminiDubKeys(settings: AppSettings): GeminiDubKeys = withContext(Dispatchers.IO) {
    val stored = try { AppSettings.geminiSlots.mapNotNull { slot -> settings.getKey(slot)?.let { slot to it } } }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { throw DubFailure(DubIssue.GEMINI_KEY_STORAGE) }
    if (stored.isEmpty()) throw DubFailure(DubIssue.GEMINI_SETUP)
    val valid = stored.mapNotNull { (slot, key) -> GeminiDubConfig.from(key)?.let { slot to it } }
        .distinctBy { it.second.fingerprint }
    if (valid.isEmpty()) throw DubFailure(DubIssue.GEMINI_KEY_FORMAT)
    GeminiDubKeys(valid.map { it.first }, valid.map { it.second })
}

/** Separate, opt-in capability test. Never accepts text from a video, SRT, or draft. */
internal suspend fun testGeminiSpeech(cacheDir: File, api: GeminiDubApi) = withContext(Dispatchers.IO) {
    val wav = api.synthesize(GeminiTake("Kore", "أهلًا، ده اختبار صوت من كادر.", "", "ar-EG"))
    val ctx = currentCoroutineContext()
    ctx.ensureActive()
    val sample = File.createTempFile("kadr-voice-test-", ".wav", cacheDir)
    try {
        sample.writeBytes(wav)
        validateGeminiSpeech(sample, null, ctx::ensureActive)
    } finally { sample.delete() }
}

private fun validateGeminiSpeech(file: File, line: Int?, check: () -> Unit) {
    val pcm = try { readSpeechWav(file, SpeechPcmHint.GEMINI_PCM16, check) }
    catch (e: DubFailure) { throw DubFailure(e.issue, line) }
    if (pcm.samples.all { it == 0.toShort() }) throw DubFailure(DubIssue.SYNTHESIS, line)
}

internal class GeminiDubMedia private constructor(val file: File, private val size: Long, private val modified: Long) {
    val signature: String get() = "${file.absolutePath}|$size|$modified"

    fun check() {
        if (!file.isFile || file.length() != size || file.lastModified() != modified) throw DubFailure(DubIssue.SOURCE_CHANGED)
    }

    companion object {
        fun from(video: SavedVideo, source: DubSource): GeminiDubMedia {
            val file = File(video.localPath)
            if (video.kind in setOf(MediaKind.HLS, MediaKind.DASH) || !file.isAbsolute || !file.isFile ||
                file.extension.lowercase() in setOf("m3u", "m3u8", "mpd")) throw DubFailure(DubIssue.GEMINI_LOCAL)
            validateGeminiPlan(source.plan)
            return GeminiDubMedia(file, file.length(), file.lastModified())
        }
    }
}

internal enum class GeminiStep { EXTRACT_AUDIO, ASSIGN_SPEAKERS, DIRECT_SCENES, RETRY_SKIPPED }
internal data class GeminiStage(val step: GeminiStep, val part: Int = 0, val total: Int = 0, val skipped: Int = 0)

/** In-memory, sheet-scoped audio memo. Same take for preview and export; no extra upload to play it again. */
private class GeminiTakeCache {
    private val takes = LinkedHashMap<GeminiTake, ByteArray>(16, 0.75f, true)
    private var bytes = 0
    operator fun get(take: GeminiTake) = takes[take]
    fun put(take: GeminiTake, wav: ByteArray) {
        val max = 8 * 1024 * 1024
        if (wav.size > max) return
        bytes -= takes.put(take, wav)?.size ?: 0
        bytes += wav.size
        val old = takes.values.iterator()
        while (bytes > max && old.hasNext()) { bytes -= old.next().size; old.remove() }
    }
}

/** Where speech goes when every Gemini key is out of quota (Groq Orpheus). It keeps the same male/female casting. */
/** One line could not be spoken by any engine: the dub skips it and carries on, and a later continue retries it. */
internal class SkipDubLine(val line: Int, val reason: String) : Exception("line $line: $reason")

internal interface GeminiSpeechFallback {
    val active: Boolean
    suspend fun activate()
    suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint
}

internal class GeminiDubSession private constructor(private val source: DubSource, private val media: GeminiDubMedia,
                                                   val direction: GeminiDirection, private val cache: GeminiTakeCache,
                                                   private val resume: DubResume?) {
    internal constructor(source: DubSource, media: GeminiDubMedia, direction: GeminiDirection, resume: DubResume? = null) :
        this(source, media, direction, GeminiTakeCache(), resume)

    /** Lines restored from the saved checkpoint (not generated again) during the current render. */
    @Volatile var resumedLines = 0
        private set

    val signature: String get() = DubResume.signature(source.file.absolutePath, source.length, source.modified, media.signature)

    fun withDirection(direction: GeminiDirection) = GeminiDubSession(source, media, direction, cache, resume)
        .also { resume?.saveDirection(it.signature, direction) }

    /** Saves which lines this render covers so the dubbing control screen can show progress between runs. */
    fun recordPlan(options: GeminiOptions) { resume?.recordPlan(source.plan, direction, options) }

    /** Call at the start of a render so the counter only reflects that run. */
    fun startRender() { resumedLines = 0 }

    fun checkSource(other: DubSource) {
        if (other != source || !source.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED)
        media.check()
    }

    fun plan(options: GeminiOptions, preview: Boolean): DubPlan {
        val lines = source.plan.lines.filter { direction.take(it, options) != null }
        if (lines.isEmpty()) throw DubFailure(DubIssue.NO_SUBTITLES)
        val plan = source.plan.copy(lines = lines)
        return if (preview) direction.preview(plan) else plan
    }

    private val storeLock = Any()

    /**
     * Generates every missing speech line on several (key, model) lanes at once and saves each to the checkpoint,
     * so the normal in-order render below finds them ready. Lines no lane could finish are left to that normal path
     * (other keys, then Groq). Returns null when there is nothing to do or no checkpoint to keep results in.
     */
    internal suspend fun prefetchSpeech(api: GeminiDubApi, options: GeminiOptions, scheduler: TtsScheduler,
                                        onProgress: suspend (TtsProgress) -> Unit): TtsOutcome? {
        val store = resume ?: return null
        val seen = mutableSetOf<GeminiTake>()
        val jobs = plan(options, preview = false).lines.mapNotNull { line ->
            val take = direction.take(line, options) ?: return@mapNotNull null
            if (!seen.add(take) || cache[take] != null || store.takeOrNull(take) != null) null else TtsJob(line.number, take)
        }
        if (jobs.isEmpty()) return null
        return scheduler.run(batchJobs(jobs, plan(options, preview = false).lines.map { it.number }),
            synth = { job, lane -> api.synthesizeOn(job.take, job.number, lane.key, lane.model) { checkSource(source) } },
            onDone = { job, wav ->
                currentCoroutineContext().ensureActive()
                if (job.isBatch) splitBatch(job, wav, store)
                else synchronized(storeLock) { store.save(job.take, wav); cache.put(job.take, wav) }
            }, onProgress = onProgress)
    }

    /** Cuts a spoken batch into its lines and saves each one as if it had been asked for alone. Throws [BatchSplitFailure] when unsure. */
    private fun splitBatch(job: TtsJob, wav: ByteArray, store: DubResume) {
        val pcm = readBatchWav(wav) ?: throw BatchSplitFailure(job.members)
        val parts = splitBatchPcm(pcm.samples, pcm.rate, job.members.map { batchWeight(it.take.text) })
            ?: throw BatchSplitFailure(job.members)
        if (pcm.rate != DUB_SAMPLE_RATE || parts.size != job.members.size) throw BatchSplitFailure(job.members)
        val wavs = parts.map { pcmToWav(pcm.rate, it) }
        synchronized(storeLock) { job.members.forEachIndexed { i, m -> store.save(m.take, wavs[i]); cache.put(m.take, wavs[i]) } }
    }

    /** Whether this line's speech is already saved (from any engine) in the checkpoint. */
    fun hasStoredSpeech(options: GeminiOptions, line: DubLine): Boolean {
        val take = direction.take(line, options) ?: return false
        return resume?.takeOrNull(take) != null
    }

    /** Writes the saved speech of a line to [output], or null when it isn't finished yet. Reads only the on-disk checkpoint. */
    fun storedSpeech(options: GeminiOptions, line: DubLine, output: File): SpeechPcmHint? {
        val take = direction.take(line, options) ?: return null
        output.writeBytes(resume?.takeOrNull(take) ?: return null)
        return SpeechPcmHint.GEMINI_PCM16
    }

    /**
     * Speaks a line with the backup voices (Groq, then Edge) and saves the result like a Gemini line, so a restart or a
     * retry reuses it. A line no backup voice can speak is skipped ([SkipDubLine]) instead of stopping the whole dub.
     */
    private suspend fun speakWithFallback(fallback: GeminiSpeechFallback, line: DubLine, take: GeminiTake, output: File): SpeechPcmHint {
        val ctx = currentCoroutineContext()
        val wav = try {
            val hint = fallback.synthesize(line, direction, output)
            ctx.ensureActive()
            val pcm = readSpeechWav(output, hint)
            pcmToWav(DUB_SAMPLE_RATE, resampleLinear(pcm.samples, pcm.rate, DUB_SAMPLE_RATE))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw SkipDubLine(line.number, if (e is EngineChainFailure) e.message.orEmpty() else describeEngineFailure(e)) }
        output.writeBytes(wav)
        synchronized(storeLock) { resume?.save(take, wav); cache.put(take, wav) }
        return SpeechPcmHint.GEMINI_PCM16
    }

    suspend fun synthesize(api: GeminiDubApi, options: GeminiOptions, line: DubLine, output: File,
                           fallback: GeminiSpeechFallback? = null): SpeechPcmHint {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val take = direction.take(line, options) ?: throw DubFailure(DubIssue.SYNTHESIS, line.number)
        // Finished lines (this session, or a saved checkpoint from before a restart) never cost a request again.
        var wav = cache[take]
        var restored = false
        if (wav == null) wav = resume?.takeOrNull(take)?.also { restored = true }
        if (wav == null) {
            if (fallback?.active == true) return speakWithFallback(fallback, line, take, output)
            wav = try { api.synthesize(take, line.number) { checkSource(source) } }
            catch (e: GeminiHttpFailure) {
                // The router only lets a limit through after waiting out per-minute limits and trying every key.
                // A server that stays overloaded after retries on every key also hands over to Groq instead of failing the dub.
                if ((e.issue != DubIssue.GEMINI_LIMIT && !e.isTransient()) || fallback == null) throw e
                fallback.activate()
                return speakWithFallback(fallback, line, take, output)
            }
        }
        ctx.ensureActive()
        output.writeBytes(wav)
        validateGeminiSpeech(output, line.number, ctx::ensureActive)
        if (cache[take] == null) {
            cache.put(take, wav)
            if (restored) resumedLines++ else resume?.save(take, wav)
        }
        return SpeechPcmHint.GEMINI_PCM16
    }
}

/** The speaker analysis saved by an earlier run on this exact source, so a restart doesn't spend quota on it again. */
internal fun restoreGeminiDub(resume: DubResume, source: DubSource, media: GeminiDubMedia): GeminiDubSession? {
    val signature = DubResume.signature(source.file.absolutePath, source.length, source.modified, media.signature)
    val direction = resume.loadDirection(signature, source.plan) ?: return null
    return GeminiDubSession(source, media, direction, resume)
}

internal suspend fun analyzeGeminiDub(cacheDir: File, source: DubSource, media: GeminiDubMedia, api: GeminiDubApi,
                                      options: GeminiOptions, resume: DubResume? = null,
                                      textFallback: (suspend (List<DubLine>) -> List<StoredCue>)? = null,
                                      stage: suspend (GeminiStage) -> Unit): GeminiDubSession =
    withContext(Dispatchers.IO) {
        if (!options.consented) throw DubFailure(DubIssue.GEMINI_CONSENT)
        fun checkSource() {
            if (!source.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED)
            media.check()
        }
        checkSource()
        // Notes saved with the subtitles (speaker, male/female, tone) replace listening to the audio again: nothing is uploaded.
        storedDirection(source.plan, StoredAnalysisFile.read(StoredAnalysisFile.forSubtitle(source.file)))?.let { stored ->
            val direction = checkGenderByPitch(cacheDir, source.plan, media, stored, null, ::checkSource)
            return@withContext GeminiDubSession(source, media, direction, resume)
                .also { it.checkSource(source); resume?.saveDirection(it.signature, it.direction) }
        }
        val ctx = currentCoroutineContext()
        val pcm = File.createTempFile("kadr-gemini-", ".pcm", cacheDir)
        try {
            stage(GeminiStage(GeminiStep.EXTRACT_AUDIO))
            try { decodeLocalPcmBounded(media.file, pcm, MAX_DUB_SECONDS, ctx::ensureActive) }
            catch (e: CancellationException) { throw e }
            catch (e: OfflineFailure) { throw DubFailure(when (e.issue) {
                OfflineIssue.TOO_LONG -> DubIssue.TOO_LARGE
                OfflineIssue.STORAGE -> DubIssue.DISK
                else -> DubIssue.GEMINI_AUDIO
            }) }
            catch (_: Exception) { throw DubFailure(DubIssue.GEMINI_AUDIO) }
            val heard = directGeminiAudio(pcm, source.plan, api, ::checkSource,
                resume?.analysis(DubResume.signature(source.file.absolutePath, source.length, source.modified, media.signature)),
                textFallback = textFallback, stage = stage)
            GeminiDubSession(source, media, checkGenderByPitch(cacheDir, source.plan, media, heard, pcm, ::checkSource), resume)
                .also { it.checkSource(source); resume?.saveDirection(it.signature, it.direction) }
        } finally { pcm.delete() }
    }

/**
 * Confirms each speaker's male/female casting by measuring the pitch of their lines locally (nothing is uploaded). A clear
 * disagreement with the model re-casts that speaker; any failure here leaves the direction as it was. [pcm] is the already
 * decoded 16 kHz audio when the caller has it, otherwise the video's audio is decoded here.
 */
internal fun checkGenderByPitch(cacheDir: File, plan: DubPlan, media: GeminiDubMedia, direction: GeminiDirection,
                                pcm: File?, check: () -> Unit): GeminiDirection {
    val own = if (pcm == null) File.createTempFile("kadr-pitch-", ".pcm", cacheDir) else null
    return try {
        val source = pcm ?: own!!.also { decodeLocalPcmBounded(media.file, it, MAX_DUB_SECONDS, check) }
        val pitches = PitchGender.speakerPitches(direction, plan) { from, count -> readPcm16(source, from, count) }
        PitchGender.reconcile(direction, pitches).first
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { direction }
    finally { own?.delete() }
}

private const val SKIPPED_RETRY_PASSES = 2
private const val SKIPPED_RETRY_PAUSE_MS = 15_000L

private val skippableToneIssues = setOf(DubIssue.GEMINI_NETWORK, DubIssue.GEMINI_SERVICE, DubIssue.GEMINI_LIMIT,
    DubIssue.GEMINI_ANALYSIS, DubIssue.GEMINI_MODEL, DubIssue.GEMINI_BLOCKED, DubIssue.GEMINI_SIZE)

internal suspend fun directGeminiAudio(pcm: File, plan: DubPlan, api: GeminiDubApi, checkSource: () -> Unit = {},
                                      checkpoint: AnalysisCheckpoint? = null,
                                      retryPause: suspend (Long) -> Unit = { delay(it) },
                                      /** Estimates speakers from the dialogue text when listening gave no speaker evidence at all. */
                                      textFallback: (suspend (List<DubLine>) -> List<StoredCue>)? = null,
                                      stage: suspend (GeminiStage) -> Unit): GeminiDirection {
    val bytes = pcm.length()
    if (bytes < 2 || bytes % 2 != 0L) throw DubFailure(DubIssue.GEMINI_AUDIO)
    if (bytes > MAX_DUB_SECONDS * SAMPLE_RATE * 2L) throw DubFailure(DubIssue.TOO_LARGE)
    val ctx = currentCoroutineContext()
    val frames = bytes / 2
    val audioEnd = frames * DUB_SAMPLE_RATE / SAMPLE_RATE
    fun slice(start: Long, end: Long): GeminiAudioSlice = GeminiAudioSlice(pcm,
        start * SAMPLE_RATE / DUB_SAMPLE_RATE, ((end * SAMPLE_RATE + DUB_SAMPLE_RATE - 1) / DUB_SAMPLE_RATE).coerceAtMost(frames))

    val tracker = GeminiSpeakerTracker()
    val parts = geminiSpeakerParts(plan, audioEnd)
    parts.forEachIndexed { i, part ->
        ctx.ensureActive()
        stage(GeminiStage(GeminiStep.ASSIGN_SPEAKERS, i + 1, parts.size))
        val audio = slice(part.start, part.end)
        // A part finished by an earlier attempt costs nothing now; only unfinished parts are sent.
        val result = checkpoint?.loadPart(i, part.start, part.end)
            // Timestamp offsets start at the first sample actually sent (after sample-rate rounding).
            ?: try {
                api.speakers(audio, checkSource).also { checkpoint?.savePart(i, part.start, part.end, it.words, it.estimated) }
            } catch (e: DubFailure) {
                // Speaker detection never stops the dub: with no usable answer this part simply has no speaker labels
                // (nothing is saved, so a later resume asks again) and its lines are cast from the text.
                if (e.issue !in skippableToneIssues) throw e
                GeminiSpeakerResult(emptyList(), estimated = true)
            }
        tracker.add(part.copy(start = audio.startFrame, end = audio.endFrame), result.words, result.estimated, ctx::ensureActive)
    }
    // No speaker evidence at all (every part failed or found no speech): estimate the speakers from the dialogue text first.
    // Only when that fails too, one voice for everything, marked uncertain, so the dub goes on instead of stopping.
    val attribution = try { tracker.finish(plan) } catch (e: DubFailure) {
        if (e.issue != DubIssue.GEMINI_ANALYSIS) throw e
        val guessed = textFallback?.let { try { it(plan.lines) } catch (c: CancellationException) { throw c } catch (_: Exception) { null } }
            ?.let { storedDirection(plan, it) }
        if (guessed != null) return guessed
        GeminiAttribution(plan.lines.associate { it.number to GeminiMatch(1, uncertain = true, estimated = true) }, listOf(1))
    }
    val scenes = geminiScenes(plan, audioEnd)
    val votes = mutableMapOf<Int, MutableList<GeminiRegister>>()
    val cues = mutableMapOf<Int, GeminiPerformance>()
    val failed = mutableListOf<Int>()
    var lastSkip: DubFailure? = null
    suspend fun analyse(i: Int, scene: com.ahcrazy.video2.core.dubbing.GeminiScene): Boolean {
        val saved = checkpoint?.loadScene(i, scene.start, scene.end)
        val notes = saved ?: try {
            val audio = slice(scene.start, scene.end)
            api.notes(audio, scene.copy(start = audio.startFrame), attribution, checkSource)
        } catch (e: DubFailure) {
            // Tone analysis is optional polish: if one scene keeps failing, keep going and come back to it at the end.
            if (e.issue !in skippableToneIssues) throw e
            lastSkip = e
            return false
        }
        if (saved == null) checkpoint?.saveScene(i, scene.start, scene.end, notes)
        notes.voices.forEach { (speaker, voice) -> votes.getOrPut(speaker) { mutableListOf() }.add(voice) }
        cues.putAll(notes.cues)
        return true
    }
    for ((i, scene) in scenes.withIndex()) {
        ctx.ensureActive()
        stage(GeminiStage(GeminiStep.DIRECT_SCENES, i + 1, scenes.size, failed.size))
        if (!analyse(i, scene)) failed += i
    }
    // Come back to the scenes that failed (the servers are often busy only for a moment): a couple of passes after a pause.
    repeat(SKIPPED_RETRY_PASSES) { pass ->
        if (failed.isEmpty()) return@repeat
        retryPause(SKIPPED_RETRY_PAUSE_MS * (pass + 1))
        val todo = failed.toList()
        failed.clear()
        for ((n, i) in todo.withIndex()) {
            ctx.ensureActive()
            stage(GeminiStage(GeminiStep.RETRY_SKIPPED, n + 1, todo.size, todo.size))
            if (!analyse(i, scenes[i])) failed += i
        }
    }
    // Nothing at all could be analysed (offline, bad key...): surface the real error instead of silently dubbing flat.
    if (scenes.isNotEmpty() && failed.size == scenes.size) throw lastSkip!!
    return directGeminiCast(attribution, votes, cues).copy(skippedScenes = failed.size)
}

private const val BATCH_MAX_LINES = 8
private const val BATCH_MAX_CHARS = 800

internal fun batchWeight(text: String) = text.count { !it.isWhitespace() }.coerceAtLeast(1)

private val sentenceEnd = charArrayOf('.', '!', '?', '؟', '…', '。', ':', '؛', ';')

/**
 * Groups neighbouring lines that share one speaker, voice, language and delivery into batches of up to [BATCH_MAX_LINES]
 * so each batch costs one request instead of one per line. [order] is the plan's line order: lines only batch when they
 * follow each other there (a line of someone else in between ends the batch). One line stays a normal single job.
 */
internal fun batchJobs(jobs: List<TtsJob>, order: List<Int>): List<TtsJob> {
    val position = order.withIndex().associate { it.value to it.index }
    val sorted = jobs.sortedBy { position[it.number] ?: Int.MAX_VALUE }
    val out = mutableListOf<TtsJob>()
    var group = mutableListOf<TtsJob>()
    var chars = 0
    fun flush() {
        if (group.size >= 2) {
            val text = group.joinToString("\n\n") { j -> j.take.text.trim().let { t -> if (t.lastOrNull()?.let { c -> c in sentenceEnd } == true) t else "$t." } }
            val first = group.first().take
            out += TtsJob(group.first().number, GeminiTake(first.voice, text, first.style, first.language), group.toList())
        } else out += group
        group = mutableListOf(); chars = 0
    }
    for (job in sorted) {
        val last = group.lastOrNull()
        val joins = last != null && position[job.number] != null && position[last.number] != null &&
            position[job.number] == position[last.number]!! + 1 &&
            job.take.voice == last.take.voice && job.take.language == last.take.language && job.take.style == last.take.style &&
            group.size < BATCH_MAX_LINES && chars + job.take.text.length <= BATCH_MAX_CHARS
        if (!joins) flush()
        group += job; chars += job.take.text.length
    }
    flush()
    return out
}
