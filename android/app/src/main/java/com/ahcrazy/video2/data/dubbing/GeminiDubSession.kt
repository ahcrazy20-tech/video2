package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.DubFlag
import com.ahcrazy.video2.core.dubbing.DubReview
import com.ahcrazy.video2.core.dubbing.DubFit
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
import com.ahcrazy.video2.core.dubbing.MAX_QUOTA_WAIT_TOTAL_MS
import com.ahcrazy.video2.core.dubbing.DubDirector
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.core.dubbing.GeminiSpeakerTracker
import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.GeminiTrait
import com.ahcrazy.video2.core.dubbing.joinStyle
import com.ahcrazy.video2.core.dubbing.personaStyle
import com.ahcrazy.video2.core.dubbing.traitOfCue
import com.ahcrazy.video2.core.dubbing.QuotaMode
import com.ahcrazy.video2.core.dubbing.SpeakerDemand
import com.ahcrazy.video2.core.dubbing.planBackupSpeakers
import com.ahcrazy.video2.core.dubbing.pickUpgradeSpeakers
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
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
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
        /**
         * [hlsDir]: where a downloaded HLS folder is joined into one audio file (reused by later calls). Without it
         * HLS is refused, as before. A real remote URL is never a file here, so it is still refused with the clear message.
         */
        fun from(video: SavedVideo, source: DubSource, hlsDir: File? = null): GeminiDubMedia {
            var file = File(video.localPath)
            val playlist = file.isAbsolute && file.isFile && com.ahcrazy.video2.data.HlsAudioJoin.isPlaylist(file)
            if (playlist && hlsDir != null && video.kind != MediaKind.DASH) {
                file = try { com.ahcrazy.video2.data.HlsAudioJoin.resolve(file, hlsDir) { } }
                catch (e: Exception) { throw DubFailure(DubIssue.GEMINI_AUDIO) }
            } else if (video.kind in setOf(MediaKind.HLS, MediaKind.DASH) || !file.isAbsolute || !file.isFile ||
                file.extension.lowercase() in setOf("m3u", "m3u8", "mpd")) throw DubFailure(DubIssue.GEMINI_LOCAL)
            validateGeminiPlan(source.plan)
            return GeminiDubMedia(file, file.length(), file.lastModified())
        }
    }
}

/** [WORDING_SCRIPT], [WORDING_SHORTEN] and [ACTING_NOTES] are text steps that run before any voice; they used to show as "Generating 0 / N". */
internal enum class GeminiStep { EXTRACT_AUDIO, ASSIGN_SPEAKERS, DIRECT_SCENES, RETRY_SKIPPED, WORDING_SCRIPT, WORDING_SHORTEN, ACTING_NOTES, QUALITY_REVIEW }
internal data class GeminiStage(val step: GeminiStep, val part: Int = 0, val total: Int = 0, val skipped: Int = 0)

/** In-memory, sheet-scoped audio memo. Same take for preview and export; no extra upload to play it again. */
private class GeminiTakeCache {
    private val takes = LinkedHashMap<GeminiTake, ByteArray>(16, 0.75f, true)
    private var bytes = 0
    // An access-ordered map changes on every read, and lanes now save finished lines from background threads while the panel and
    // the partial-dub builder read it: every method takes the same lock.
    @Synchronized operator fun get(take: GeminiTake) = takes[take]
    @Synchronized fun remove(take: GeminiTake) { takes.remove(take)?.let { bytes -= it.size } }
    @Synchronized fun put(take: GeminiTake, wav: ByteArray) {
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
    /** Name of the engine that spoke the latest line, so the dub can keep a speaker on one engine. Null when unknown. */
    val lastEngine: String? get() = null
    /** Asks for this engine to be tried first for the next lines (the one that spoke this speaker before). */
    fun prefer(engine: String?) {}
}

/**
 * The user chose "wait and retry Gemini" for when its quota runs out: [await] sleeps for about [minutes] (or until the
 * next key is due, if that is sooner), shows the countdown, and returns how many milliseconds it really waited.
 */
internal fun interface GeminiQuotaWait {
    suspend fun await(minutes: Int): Long
}

/**
 * Thrown when switching to the backup voice moves speakers who already have lines in the render in progress, so that
 * render has to start over. Every finished line is reused (Gemini lines of the other speakers stay as they are).
 */
internal class SpeakerReassigned : Exception("speakers moved to the backup voice")

/** Marks a saved line as spoken by a backup voice: the same speaker and gender, but never mixed up with the Gemini take. */
private const val BACKUP_VOICE_PREFIX = "backup:"
internal fun GeminiTake.asBackupTake() = copy(voice = BACKUP_VOICE_PREFIX + voice.removePrefix(BACKUP_VOICE_PREFIX))

private const val MAX_REASSIGN_RESTARTS = 3

/** Runs a render and, when a quota switch moved speakers mid-way, runs it again (finished lines cost nothing). */
internal suspend fun <T> retryOnReassign(block: suspend () -> T): T {
    var restarts = 0
    while (true) {
        try { return block() }
        catch (e: SpeakerReassigned) { if (++restarts > MAX_REASSIGN_RESTARTS) throw DubFailure(DubIssue.SYNTHESIS) }
    }
}

internal class GeminiDubSession private constructor(private val source: DubSource, private val media: GeminiDubMedia,
                                                   val direction: GeminiDirection, private val cache: GeminiTakeCache,
                                                   private val resume: DubResume?) {
    internal constructor(source: DubSource, media: GeminiDubMedia, direction: GeminiDirection, resume: DubResume? = null) :
        this(source, media, direction, GeminiTakeCache(), resume)

    /** Lines restored from the saved checkpoint (not generated again) during the current render. */
    @Volatile var resumedLines = 0
        private set

    /** Speakers whose lines all use a backup voice this round, and the backup engine that speaks each of them. */
    private val moved: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val engines = java.util.concurrent.ConcurrentHashMap<Int, String>()
    /** Lines already spoken in the render in progress, to know when a switch would change a voice that was already used. */
    private val rendered = mutableSetOf<Int>()
    private var waitedMs = 0L

    init {
        resume?.loadSpeakerEngines()?.let { (savedMoved, savedEngines) -> moved += savedMoved; engines.putAll(savedEngines) }
    }

    /** Acting directions per line number (see [DubDirector]); empty until [directLines] ran or when the setting is off. */
    private val directions = java.util.concurrent.ConcurrentHashMap<Int, String>()

    /** The take for [line] with its director's note as the speech style, when it has one. */
    private fun directedTake(line: DubLine, options: GeminiOptions): GeminiTake? =
        direction.take(line, options)?.let { t ->
            // The director's note replaces the stock tone; a child's or an old person's way of speaking stays in front of it.
            val note = directions[line.number]
            when {
                note != null -> t.copy(style = joinStyle(personaStyle(direction.traitOfCue(line.number)), note))
                t.style.isNotBlank() || !t.text.trimEnd().endsWithQuestion() -> t
                storedAny(t) || storedAny(t.asBackupTake()) -> t
                else -> t.copy(style = com.ahcrazy.video2.core.dubbing.GeminiTone.QUESTIONING.style)
            }
        }

    /**
     * Asks a text model for one acting direction per beat of this plan and keeps them for the speech requests. Saved per video
     * and wording, so a resumed or repeated dub speaks every line with the same style (a changed style would be a new take).
     * Any failure leaves the stock tones in place.
     */
    suspend fun directLines(context: android.content.Context, translations: com.ahcrazy.video2.data.TranslationManager, videoId: String,
                            options: GeminiOptions, cacheOnly: Boolean = false) =
        timedStep("acting notes") { directLinesBody(context, translations, videoId, options, cacheOnly) }

    private suspend fun directLinesBody(context: android.content.Context, translations: com.ahcrazy.video2.data.TranslationManager, videoId: String,
                                        options: GeminiOptions, cacheOnly: Boolean) {
        val lines = source.plan.lines
        val beats = DubDirector.beats(lines, { speakerOf(it) }, { l ->
            val reg = direction.cast.firstOrNull { it.id == speakerOf(l) }?.register
            val sound = when (direction.cast.firstOrNull { it.id == speakerOf(l) }?.trait) { GeminiTrait.CHILDLIKE -> "child's voice"; GeminiTrait.ELDERLY -> "elderly voice"; else -> null }
            listOfNotNull(when (reg) { GeminiRegister.MASCULINE -> "male"; GeminiRegister.FEMININE -> "female"; else -> null }, sound,
                direction.performance[l.number]?.tone?.takeIf { it != GeminiTone.NATURAL }?.name?.lowercase()).joinToString(", ").ifEmpty { "voice unknown" }
        }, { l -> direction.take(l, options) != null && matchesSpeech(l) })
        if (beats.isEmpty()) return
        val file = DubDirectorStore.file(context, videoId, lines)
        val saved = DubDirectorStore.read(file)
        val found = LinkedHashMap<Int, String>(saved)
        val todo = beats.filter { b -> b.lines.any { it !in saved } }
        if (!cacheOnly && todo.isNotEmpty()) {
            val language = options.language?.let { code -> com.ahcrazy.video2.core.model.SubLang.entries.firstOrNull { it.code == code }?.englishName } ?: "the same language as the lines"
            try {
                // A few minutes at most: the voices must not wait for acting notes (what was found is kept, the rest stay stock tones).
                kotlinx.coroutines.withTimeoutOrNull(DIRECTOR_NOTES_TIMEOUT_MS) {
                    // A few batches at a time: they are independent, and the limit above is the same.
                    val clock = BatchClock("acting notes", NOTES_PARALLEL)
                    try {
                        val queue = ArrayDeque(todo.chunked(DubDirector.BATCH_BEATS))
                        while (queue.isNotEmpty()) {
                            currentCoroutineContext().ensureActive()
                            val round = List(minOf(NOTES_PARALLEL, queue.size)) { queue.removeFirst() }
                            clock.round(round) { batch ->
                                val reply = try { translations.askAnyChat(DubDirector.system(language), DubDirector.user(batch)) }
                                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                                val notes = DubDirector.lineNotes(batch, DubDirector.parse(reply, batch))
                                synchronized(found) { found.putAll(notes) }
                            }
                        }
                    } finally { clock.log() }
                } ?: com.ahcrazy.video2.data.DiagLog.log("dub", "director notes: stopped after the time limit, ${found.size} lines directed")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { com.ahcrazy.video2.data.DiagLog.log("dub", "director notes failed", e) }
            if (found.size > saved.size) DubDirectorStore.write(file, found)
        }
        // A line already spoken in its stock tone by an earlier run keeps it: a new style would be a new take and cost quota again.
        val byNumber = lines.associateBy { it.number }
        directions.putAll(found.filter { (number, _) ->
            // A line any engine already spoke in its stock tone (Gemini, or a backup voice) keeps it: a new style is a new take.
            byNumber[number]?.let { l -> direction.take(l, options)?.let { !storedAny(it) && !storedAny(it.asBackupTake()) } } ?: false
        })
        com.ahcrazy.video2.data.DiagLog.log("dub", "director notes: ${found.size} of ${lines.size} lines directed, ${directions.size} new styles used")
        // The styles change which file each line is kept in: the progress marks are written again with them.
        recordPlan(options)
    }

    private fun matchesSpeech(line: DubLine) = direction.matches[line.number] != null

    private fun speakerOf(line: DubLine): Int = direction.matches[line.number]?.speaker ?: -1

    private fun storedAny(take: GeminiTake): Boolean = cache[take] != null || resume?.has(take) == true

    private fun saveEngines() { resume?.saveSpeakerEngines(moved.toSet(), engines.toMap()) }

    /** The take under which this line is saved: the Gemini take, or the backup take once its speaker has been moved. */
    private fun takeFor(line: DubLine, options: GeminiOptions, backupAllowed: Boolean = true): GeminiTake? {
        val base = directedTake(line, options) ?: return null
        return if (backupAllowed && speakerOf(line) in moved) base.asBackupTake() else base
    }

    val signature: String get() = DubResume.signature(source.file.absolutePath, source.length, source.modified, media.signature)

    fun withDirection(direction: GeminiDirection) = GeminiDubSession(source, media, direction, cache, resume)
        .also { resume?.saveDirection(it.signature, direction) }

    /** Saves which lines this render covers so the dubbing control screen can show progress between runs. */
    /** Marks the take each line really uses (with its acting style, if it has one), so progress counts the right files. */
    fun recordPlan(options: GeminiOptions) { resume?.recordPlan(source.plan) { directedTake(it, options) } }

    /**
     * Call at the start of a render so the counter only reflects that run. With [options] it also starts a new round: speakers
     * go back to Gemini, except those whose lines were mostly spoken by the backup voice already (redoing those on Gemini
     * would spend quota to change voices that are finished). Without [options] the speakers stay as they were.
     */
    fun startRender(options: GeminiOptions? = null) {
        resumedLines = 0
        waitedMs = 0L
        synchronized(rendered) { rendered.clear() }
        if (options == null) return
        val lines = runCatching { plan(options, preview = false).lines }.getOrNull() ?: return
        val keep = lines.groupBy { speakerOf(it) }.filter { (speaker, own) ->
            val takes = own.mapNotNull { directedTake(it, options) }
            val backup = takes.count { storedAny(it.asBackupTake()) }
            val gemini = takes.count { storedAny(it) }
            speaker in moved && backup > 0 && gemini < takes.size && backup * 2 >= takes.size
        }.keys
        if (moved.retainAll(keep)) saveEngines()
    }

    /**
     * Gemini's quota is spent: every speaker who still has lines to speak moves to the backup voice, from their first line
     * (same gender, one engine each), so no speaker is split between two voices. Throws [SpeakerReassigned] when a moved
     * speaker already has lines in the render in progress; that render then starts over and reuses the finished lines.
     */
    private fun moveSpeakersToBackup(options: GeminiOptions, current: DubLine) {
        val lines = plan(options, preview = false).lines
        val pending = lines.filter { l -> directedTake(l, options)?.let { !storedAny(it) } == true }.map { speakerOf(it) }.toSet() + speakerOf(current)
        val added = pending - moved
        if (added.isEmpty()) return
        moved += added
        saveEngines()
        val numbers = lines.filter { speakerOf(it) in added }.map { it.number }.toSet()
        val clash = synchronized(rendered) { rendered.any { it in numbers }.also { if (it) rendered.clear() } }
        if (clash) throw SpeakerReassigned()
    }

    /**
     * Smart quota planner: when the dub needs more speech requests than Gemini's free daily quota gives ([capacityRequests]),
     * the speakers who say the least go to the backup voices from their first line, so the important voices stay on Gemini.
     * Speakers who already have Gemini lines saved are never moved. Returns how many speakers were handed over.
     */
    fun planQuota(options: GeminiOptions, capacityRequests: Int): Int {
        if (options.quotaMode != QuotaMode.SWITCH || capacityRequests <= 0) return 0
        val lines = runCatching { plan(options, preview = false).lines }.getOrNull() ?: return 0
        val order = lines.map { it.number }
        fun jobsOf(speakers: Set<Int>) = lines.filter { speakerOf(it) in speakers }.mapNotNull { l ->
            directedTake(l, options)?.takeIf { !storedAny(it) && !storedAny(it.asBackupTake()) }?.let { TtsJob(l.number, it) }
        }
        val demands = lines.groupBy { speakerOf(it) }.filterKeys { it !in moved && it >= 0 }.map { (speaker, own) ->
            val locked = own.any { l -> directedTake(l, options)?.let { storedAny(it) } == true }
            SpeakerDemand(speaker, own.sumOf { batchWeight(it.text) }, batchJobs(jobsOf(setOf(speaker)), order).size, locked)
        }
        val backup = planBackupSpeakers(demands, capacityRequests) { set -> batchJobs(jobsOf(set), order).size }
        // Speakers with nothing left to ask Gemini for need no move.
        val added = backup.filter { sp -> demands.first { it.speaker == sp }.requestsIfAlone > 0 }.toSet()
        if (added.isEmpty()) return 0
        moved += added
        saveEngines()
        return added.size
    }

    /** Speakers that are on a backup voice now. */
    fun backupSpeakers(): Set<Int> = moved.toSet()

    /**
     * Progressive dub, night step: speakers on backup voices go back to Gemini, most important first, as many whole speakers
     * as today's quota ([capacityRequests] speech requests) covers. Their lines get Gemini takes (lines already made by Gemini
     * cost nothing); the backup takes stay saved. Returns how many speakers were moved back.
     */
    fun planUpgrade(options: GeminiOptions, capacityRequests: Int): Int {
        if (moved.isEmpty() || capacityRequests <= 0) return 0
        val lines = runCatching { plan(options, preview = false).lines }.getOrNull() ?: return 0
        val order = lines.map { it.number }
        fun jobsOf(speakers: Set<Int>) = lines.filter { speakerOf(it) in speakers }.mapNotNull { l ->
            directedTake(l, options)?.takeIf { !storedAny(it) }?.let { TtsJob(l.number, it) }
        }
        val demands = lines.groupBy { speakerOf(it) }.filterKeys { it in moved }.map { (speaker, own) ->
            SpeakerDemand(speaker, own.sumOf { batchWeight(it.text) }, batchJobs(jobsOf(setOf(speaker)), order).size)
        }
        val back = pickUpgradeSpeakers(demands, capacityRequests) { set -> batchJobs(jobsOf(set), order).size }
        if (back.isEmpty()) return 0
        moved -= back
        back.forEach { engines.remove(it) }
        saveEngines()
        return back.size
    }

    /** Same subtitle file (and language) as this session's source; the plan may differ after the script/shorten passes. */
    fun sameFileAs(other: DubSource) = other.file == source.file && other.length == source.length && other.modified == source.modified &&
        other.translated == source.translated && other.language == source.language

    /** The same analysis (speakers, voices) over the reworded plan, so a dub started after a preview keeps the new wording. */
    fun withSource(next: DubSource): GeminiDubSession =
        if (next.plan == source.plan || !sameFileAs(next)) this else GeminiDubSession(next, media, direction, cache, resume)

    /**
     * Local dubbing: every speaker who still has a line to speak moves to the backup voices from their first line (same
     * gender, one voice each), so no request goes to Gemini at all. Speakers with every line already saved stay as they are.
     */
    fun moveAllToBackup(options: GeminiOptions) {
        val lines = plan(options, preview = false).lines
        val pending = lines.filter { l -> directedTake(l, options)?.let { !storedAny(it) } == true }.map { speakerOf(it) }.toSet()
        val added = pending - moved
        if (added.isEmpty()) return
        moved += added
        saveEngines()
    }

    fun checkSource(other: DubSource) {
        // Only the file counts: the reworded plan of the script/shorten passes is not "the source changed".
        if (!sameFileAs(other) || !source.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED)
        media.check()
    }

    fun plan(options: GeminiOptions, preview: Boolean): DubPlan {
        val lines = source.plan.lines.filter { directedTake(it, options) != null }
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
    private companion object { const val REVIEW_LIMIT_MS = 150_000L }

    internal suspend fun prefetchSpeech(api: GeminiDubApi, options: GeminiOptions, scheduler: TtsScheduler,
                                        onProgress: suspend (TtsProgress) -> Unit): TtsOutcome? {
        val store = resume ?: return null
        val seen = mutableSetOf<GeminiTake>()
        val jobs = plan(options, preview = false).lines.mapNotNull { line ->
            if (speakerOf(line) in moved) return@mapNotNull null
            val take = directedTake(line, options) ?: return@mapNotNull null
            // `has` only looks at the file: reading the whole recording of every saved line just to learn that it exists cost tens of MB of reads.
            if (!seen.add(take) || cache[take] != null || store.has(take)) null else TtsJob(line.number, take)
        }
        if (jobs.isEmpty()) return null
        val batched = batchJobs(jobs, plan(options, preview = false).lines.map { it.number })
        return scheduler.run(batched,
            synth = { job, lane -> api.synthesizeOn(job.take, job.number, lane.key, lane.model) { checkSource(source) } },
            onDone = { job, wav ->
                currentCoroutineContext().ensureActive()
                if (job.isBatch) splitBatch(job, wav, store)
                else synchronized(storeLock) { store.save(job.take, wav); cache.put(job.take, wav) }
            }, onProgress = onProgress).also {
            // The number that tells whether the pauses between lines are good enough for batches (read it after a real dub).
            val groups = batched.count { b -> b.isBatch }
            if (groups > 0) com.ahcrazy.video2.data.DiagLog.log("dub", "split: $groups batches of ${jobs.size} lines asked, ${it.batchesCut} cut cleanly, ${it.batchesRejected} rejected and asked again smaller")
        }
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
        val take = takeFor(line, options) ?: return false
        return resume?.has(take) == true
    }

    /** Whether this line has speech saved right now (this session or the checkpoint). */
    fun speechSaved(options: GeminiOptions, line: DubLine): Boolean {
        return runCatching { takeFor(line, options)?.let(::storedAny) == true }.getOrDefault(false)
    }

    /** A speaker moved to a backup voice can't be redone with Gemini alone: its lines belong to the backup engine. */
    fun canRegenerate(line: DubLine): Boolean = speakerOf(line) !in moved

    /** Drops this line's saved speech (memory and disk) so that the next request makes it again. Other lines are untouched. */
    fun forgetSpeech(options: GeminiOptions, line: DubLine) {
        val take = takeFor(line, options) ?: return
        synchronized(storeLock) { cache.remove(take); resume?.delete(take) }
    }

    /** Review studio: speaks one line with Gemini only (no backup voice, no waiting) and saves it like a normal line. */
    suspend fun studioSpeak(api: GeminiDubApi, options: GeminiOptions, line: DubLine, output: File): SpeechPcmHint =
        speak(api, options, line, output, null, null)

    /**
     * Dubbing director: listens (locally, no quota) to every saved Gemini line, flags real defects (silence, cut-off, far too
     * short, distortion) and redoes up to [budget] of the worst ones. A redone line is judged again and, if it is still bad,
     * the better-sounding of the two is not guessed: the new take stays and is only counted as not fixed.
     */
    suspend fun directorReview(api: GeminiDubApi, options: GeminiOptions, budget: Int, toneBudget: Int = 0): DirectorReport =
        timedStep("quality review") { directorReviewBody(api, options, budget, toneBudget) }

    private suspend fun directorReviewBody(api: GeminiDubApi, options: GeminiOptions, budget: Int, toneBudget: Int): DirectorReport {
        val ctx = currentCoroutineContext()
        val lines = plan(options, preview = false)
        val flags = mutableMapOf<Int, Set<DubFlag>>()
        val tmp = File.createTempFile("kadr-review", ".wav")
        try {
            suspend fun judge(index: Int): Set<DubFlag>? {
                val line = lines.lines[index]
                val hint = storedSpeech(options, line, tmp) ?: return null
                return runCatching {
                    val pcm = readSpeechWav(tmp, hint)
                    DubReview.assess(pcm.samples, pcm.rate, line.text, DubFit.allowedSeconds(lines, index))
                }.getOrNull()
            }
            lines.lines.forEachIndexed { i, line ->
                ctx.ensureActive()
                if (canRegenerate(line)) judge(i)?.takeIf { it.isNotEmpty() }?.let { flags[i] = it }
            }
            var redone = 0
            var fixed = 0
            // The whole review is bounded: a resting Gemini made every tone check wait its full 60 s (6 of them = a silent 6 minutes in the build 497 log).
            val deadline = System.currentTimeMillis() + REVIEW_LIMIT_MS
            fun left() = deadline - System.currentTimeMillis()
            for (i in DubReview.pickRedo(flags, budget)) {
                ctx.ensureActive()
                if (left() <= 0) break
                val line = lines.lines[i]
                try {
                    forgetSpeech(options, line)
                    kotlinx.coroutines.withTimeoutOrNull(left().coerceAtLeast(1L)) { studioSpeak(api, options, line, tmp) } ?: break
                    redone++
                    if (judge(i)?.none { it.redo } != false) fixed++
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { break } // quota or network: stop spending, the normal render fills any missing line
            }
            // Tone judging (quota-aware): only the hardest-delivery lines, a handful of requests, and it stops at the first refusal.
            var toneChecked = 0
            var toneRedone = 0
            if (toneBudget > 0) {
                val styles = lines.lines.indices.filter { canRegenerate(lines.lines[it]) && it !in flags }
                    .mapNotNull { i -> takeFor(lines.lines[i], options)?.style?.takeIf { it.isNotBlank() }?.let { i to it } }.toMap()
                var redoLeft = (toneBudget + 1) / 2
                for (i in DubReview.toneCandidates(styles, { lines.lines[it].text.length }, toneBudget)) {
                    ctx.ensureActive()
                    if (left() <= 0) break
                    val line = lines.lines[i]
                    try {
                        if (storedSpeech(options, line, tmp) == null) continue
                        val score = kotlinx.coroutines.withTimeoutOrNull(minOf(60_000L, left()).coerceAtLeast(1L)) {
                            api.judgeTone(tmp.readBytes(), line.text, styles.getValue(i), line.number)
                        }
                        if (score == null) { com.ahcrazy.video2.data.DiagLog.log("dub", "review: no answer for a tone check, the rest are skipped"); break }
                        toneChecked++
                        if (DubReview.toneNeedsRedo(score) && redoLeft > 0) {
                            redoLeft--
                            forgetSpeech(options, line)
                            kotlinx.coroutines.withTimeoutOrNull(left().coerceAtLeast(1L)) { studioSpeak(api, options, line, tmp) } ?: break
                            toneRedone++
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { break } // quota or network: stop judging, the normal render carries on
                }
            }
            return DirectorReport(lines.lines.size, flags.size, redone, fixed, flags.count { (_, f) -> DubFlag.TOO_FAST in f },
                toneChecked, toneRedone)
        } finally { tmp.delete() }
    }

    /** Writes the saved speech of a line to [output], or null when it isn't finished yet. Reads only the on-disk checkpoint. */
    fun storedSpeech(options: GeminiOptions, line: DubLine, output: File): SpeechPcmHint? {
        val take = takeFor(line, options) ?: return null
        output.writeBytes(resume?.takeOrNull(take) ?: return null)
        return SpeechPcmHint.GEMINI_PCM16
    }

    /**
     * Speaks a line with the backup voices (Groq, then Edge) and saves the result like a Gemini line, so a restart or a
     * retry reuses it. A line no backup voice can speak is skipped ([SkipDubLine]) instead of stopping the whole dub.
     * The speaker keeps the engine that spoke their earlier lines, so one speaker is one voice.
     */
    private suspend fun speakWithFallback(fallback: GeminiSpeechFallback, line: DubLine, take: GeminiTake, output: File): SpeechPcmHint {
        val ctx = currentCoroutineContext()
        val speaker = speakerOf(line)
        fallback.prefer(engines[speaker])
        val wav = try {
            var samples = ShortArray(0)
            // A voice that answers with silence is asked once more; silence is never saved as the line's take (it would be reused forever).
            for (attempt in 1..2) {
                val hint = fallback.synthesize(line, direction, output)
                ctx.ensureActive()
                val pcm = readSpeechWav(output, hint)
                samples = resampleLinear(pcm.samples, pcm.rate, DUB_SAMPLE_RATE)
                if (samples.any { it != 0.toShort() }) break
                com.ahcrazy.video2.data.DiagLog.log("dub", "line ${line.number}: backup voice (${fallback.lastEngine ?: "?"}) returned silence, attempt $attempt")
            }
            if (samples.none { it != 0.toShort() }) throw SkipDubLine(line.number, "the voice returned silence")
            pcmToWav(DUB_SAMPLE_RATE, samples)
        } catch (e: SkipDubLine) { throw e }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw SkipDubLine(line.number, if (e is EngineChainFailure) e.message.orEmpty() else describeEngineFailure(e)) }
        output.writeBytes(wav)
        fallback.lastEngine?.let { if (engines.putIfAbsent(speaker, it) == null) saveEngines() }
        synchronized(storeLock) { resume?.save(take, wav); cache.put(take, wav) }
        return SpeechPcmHint.GEMINI_PCM16
    }

    /** One Gemini request that waits (as the user chose) when the quota is spent, instead of handing over to the backup voice. */
    private suspend fun waitForGemini(api: GeminiDubApi, take: GeminiTake, line: DubLine, first: GeminiHttpFailure,
                                      options: GeminiOptions, wait: GeminiQuotaWait): ByteArray {
        var failure = first
        while (true) {
            if (waitedMs >= MAX_QUOTA_WAIT_TOTAL_MS) throw failure
            waitedMs += wait.await(options.quotaWaitMinutes).coerceAtLeast(1L)
            try { return api.synthesize(take, line.number) { checkSource(source) } }
            catch (e: GeminiHttpFailure) {
                if (e.issue != DubIssue.GEMINI_LIMIT && !e.isTransient()) throw e
                failure = e
            }
        }
    }

    suspend fun synthesize(api: GeminiDubApi, options: GeminiOptions, line: DubLine, output: File,
                           fallback: GeminiSpeechFallback? = null, quotaWait: GeminiQuotaWait? = null): SpeechPcmHint {
        val hint = speak(api, options, line, output, fallback, quotaWait)
        synchronized(rendered) { rendered += line.number }
        return hint
    }

    private suspend fun speak(api: GeminiDubApi, options: GeminiOptions, line: DubLine, output: File,
                              fallback: GeminiSpeechFallback?, quotaWait: GeminiQuotaWait?, retried: Boolean = false): SpeechPcmHint {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val base = directedTake(line, options) ?: throw DubFailure(DubIssue.SYNTHESIS, line.number)
        // A moved speaker's lines are saved apart from the Gemini ones, so the two voices are never mixed up.
        val onBackup = fallback != null && speakerOf(line) in moved
        var take = if (onBackup) base.asBackupTake() else base
        // Finished lines (this session, or a saved checkpoint from before a restart) never cost a request again.
        var wav = cache[take]
        var restored = false
        if (wav == null && !retried) wav = resume?.takeOrNull(take)?.also { restored = true }
        if (wav == null) {
            if (onBackup) return speakWithFallback(fallback!!, line, take, output)
            wav = try { api.synthesize(take, line.number) { checkSource(source) } }
            catch (e: GeminiHttpFailure) {
                // The router only lets a limit through after waiting out per-minute limits and trying every key.
                val busy = e.issue == DubIssue.GEMINI_LIMIT || e.isTransient()
                if (busy && options.quotaMode == QuotaMode.WAIT && quotaWait != null) waitForGemini(api, take, line, e, options, quotaWait)
                else {
                    // A server that stays overloaded after retries on every key also hands over to the backup voice instead of failing the dub.
                    if (!busy || fallback == null) throw e
                    fallback.activate()
                    moveSpeakersToBackup(options, line)
                    take = base.asBackupTake()
                    return speakWithFallback(fallback, line, take, output)
                }
            }
        }
        ctx.ensureActive()
        output.writeBytes(wav)
        try { validateGeminiSpeech(output, line.number, ctx::ensureActive) }
        catch (e: DubFailure) {
            // A saved take that is silent or damaged must not stop the dub again on every resume: forget it and speak the line once more.
            if (!restored || retried) throw e
            com.ahcrazy.video2.data.DiagLog.log("dub", "saved take of line ${line.number} was unusable (${e.issue.name}); speaking it again")
            resume?.delete(take)
            return speak(api, options, line, output, fallback, quotaWait, retried = true)
        }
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

/** Most parts/scenes of one long video analysed at the same time (one per Gemini key, never more than this). */
private const val MAX_PARALLEL_ANALYSIS = 6

/** Runs [block] for every item with at most [limit] at a time and returns the results in the order of [items]. */
internal suspend fun <T, R> mapOrdered(items: List<T>, limit: Int, block: suspend (T) -> R): List<R> {
    if (limit <= 1 || items.size <= 1) return items.map { block(it) }
    val gate = kotlinx.coroutines.sync.Semaphore(limit)
    return kotlinx.coroutines.coroutineScope {
        items.map { item -> async { gate.withPermit { block(item) } } }.awaitAll()
    }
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
    // Long videos: the parts are listened to on several keys at once (up to one per key); results are then fed to the tracker
    // in order, because it follows speakers from one part to the next.
    val workers = api.keyCount.coerceIn(1, MAX_PARALLEL_ANALYSIS)
    var partsDone = 0
    val partResults = mapOrdered(parts.indices.toList(), workers) { i ->
        ctx.ensureActive()
        val part = parts[i]
        val audio = slice(part.start, part.end)
        // A part finished by an earlier attempt costs nothing now; only unfinished parts are sent.
        val result = checkpoint?.loadPart(i, part.start, part.end)
            ?: try {
                api.speakers(audio, checkSource).also { checkpoint?.savePart(i, part.start, part.end, it.words, it.estimated) }
            } catch (e: DubFailure) {
                // Speaker detection never stops the dub: with no usable answer this part simply has no speaker labels
                // (nothing is saved, so a later resume asks again) and its lines are cast from the text.
                if (e.issue !in skippableToneIssues) throw e
                GeminiSpeakerResult(emptyList(), estimated = true)
            }
        stage(GeminiStage(GeminiStep.ASSIGN_SPEAKERS, synchronized(parts) { ++partsDone }, parts.size))
        result
    }
    parts.forEachIndexed { i, part ->
        ctx.ensureActive()
        val audio = slice(part.start, part.end)
        // Timestamp offsets start at the first sample actually sent (after sample-rate rounding).
        tracker.add(part.copy(start = audio.startFrame, end = audio.endFrame), partResults[i].words, partResults[i].estimated, ctx::ensureActive)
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
    val traitVotes = mutableMapOf<Int, MutableList<GeminiTrait>>()
    val failed = mutableListOf<Int>()
    var lastSkip: DubFailure? = null
    /** The notes of one scene (a saved checkpoint costs nothing), or null when it could not be analysed right now. */
    suspend fun fetch(i: Int, scene: com.ahcrazy.video2.core.dubbing.GeminiScene): GeminiNotes? {
        val saved = checkpoint?.loadScene(i, scene.start, scene.end)
        val notes = saved ?: try {
            val audio = slice(scene.start, scene.end)
            api.notes(audio, scene.copy(start = audio.startFrame), attribution, checkSource)
        } catch (e: DubFailure) {
            // Tone analysis is optional polish: if one scene keeps failing, keep going and come back to it at the end.
            if (e.issue !in skippableToneIssues) throw e
            lastSkip = e
            return null
        }
        if (saved == null) checkpoint?.saveScene(i, scene.start, scene.end, notes)
        return notes
    }
    fun merge(notes: GeminiNotes) {
        notes.voices.forEach { (speaker, voice) -> votes.getOrPut(speaker) { mutableListOf() }.add(voice) }
        notes.traits.forEach { (speaker, trait) -> traitVotes.getOrPut(speaker) { mutableListOf() }.add(trait) }
        cues.putAll(notes.cues)
    }
    suspend fun analyse(i: Int, scene: com.ahcrazy.video2.core.dubbing.GeminiScene): Boolean =
        fetch(i, scene)?.also(::merge) != null
    // Scenes run on several keys at once; merging in scene order keeps the result the same as a one-by-one run.
    var scenesDone = 0
    val sceneNotes = mapOrdered(scenes.indices.toList(), workers) { i ->
        ctx.ensureActive()
        val notes = fetch(i, scenes[i])
        stage(GeminiStage(GeminiStep.DIRECT_SCENES, synchronized(scenes) { ++scenesDone }, scenes.size, synchronized(failed) { failed.size }))
        notes
    }
    sceneNotes.forEachIndexed { i, notes -> if (notes == null) failed += i else merge(notes) }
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
    // The sound heard most often for a speaker wins; ties fall back to the neutral order.
    val traits = traitVotes.mapValues { (_, list) -> list.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key }
    return directGeminiCast(attribution, votes, cues, traits).copy(skippedScenes = failed.size)
}

/**
 * Lines per speech request. The spoken batch is cut back into its lines from the pauses between them; measured on real speech,
 * 2-4 lines are cut right almost always (99% accepted, 4% of lines cut wrong), 6 lines 92% / 10%, 12 lines only 52% / 19%, and a
 * rejected batch costs a request per line again. So batches stay small and stop early at a sentence end; a rejected one is
 * halved (see [halveBatch]) instead of being asked line by line.
 */
private const val BATCH_MAX_LINES = 6
/** From this many lines on, a batch is closed as soon as its last line ends a sentence (a real pause follows it). */
private const val BATCH_SOFT_LINES = 4
private const val BATCH_MAX_CHARS = 1100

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
        out += batchOf(group)
        group = mutableListOf(); chars = 0
    }
    for (job in sorted) {
        val last = group.lastOrNull()
        val joins = last != null && position[job.number] != null && position[last.number] != null &&
            position[job.number] == position[last.number]!! + 1 &&
            job.take.voice == last.take.voice && job.take.language == last.take.language && job.take.style == last.take.style &&
            group.size < BATCH_MAX_LINES && chars + job.take.text.length <= BATCH_MAX_CHARS &&
            !(group.size >= BATCH_SOFT_LINES && endsSentence(last!!.take.text))
        if (!joins) flush()
        group += job; chars += job.take.text.length
    }
    flush()
    return out
}

private fun endsSentence(text: String) = text.trim().lastOrNull()?.let { it in sentenceEnd } == true

/** One request for [group] (a single line stays a normal job): the lines are spoken as paragraphs, each ending like a sentence. */
internal fun batchOf(group: List<TtsJob>): List<TtsJob> {
    if (group.size < 2) return group
    val text = group.joinToString("\n\n") { j -> j.take.text.trim().let { t -> if (t.lastOrNull()?.let { c -> c in sentenceEnd } == true) t else "$t." } }
    val first = group.first().take
    return listOf(TtsJob(group.first().number, GeminiTake(first.voice, text, first.style, first.language), group.toList()))
}

/**
 * The jobs to ask for after a spoken batch could not be cut back into its lines: two smaller batches (the first half is the
 * larger one), so one bad cut costs about two requests instead of one per line. Two lines are asked for one by one.
 */
internal fun halveBatch(members: List<TtsJob>): List<TtsJob> {
    if (members.size < 3) return members
    return members.chunked((members.size + 1) / 2).flatMap { batchOf(it) }
}

/** Outcome of the dubbing director's review: lines checked, lines flagged, redone, redone and now clean, reported as too fast. */
internal data class DirectorReport(val checked: Int, val flagged: Int, val redone: Int, val fixed: Int, val tooFast: Int,
                                   val toneChecked: Int = 0, val toneRedone: Int = 0)

private const val DIRECTOR_NOTES_TIMEOUT_MS = 3 * 60_000L
/** Batches of acting notes asked at the same time. */
private const val NOTES_PARALLEL = 3


internal fun String.endsWithQuestion(): Boolean = trimEnd(' ', '»', '"', '”', ')').lastOrNull() in listOf('؟', '?')
