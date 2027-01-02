package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.data.DiagLog
import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import com.ahcrazy.video2.core.dubbing.DUB_SAMPLE_RATE
import com.ahcrazy.video2.core.dubbing.MouthSync
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubLevel
import com.ahcrazy.video2.core.dubbing.FitPolicy
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.DubFit
import com.ahcrazy.video2.core.dubbing.LocalNeuralPhrasing
import com.ahcrazy.video2.core.dubbing.LocalNeuralCast
import com.ahcrazy.video2.core.dubbing.DubPlan
import kotlinx.coroutines.CancellationException
import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.dubbing.DubVoice
import com.ahcrazy.video2.core.dubbing.CinematicFx
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.LineFx
import com.ahcrazy.video2.core.dubbing.SpeechPcm
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.TimedDubWav
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.dubbing.readSpeechWav
import com.ahcrazy.video2.core.model.DubbedInfo
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.data.LibraryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

internal data class DubSource(val plan: DubPlan, val language: String?, val translated: Boolean,
                              val file: File, val length: Long, val modified: Long) {
    fun stillExists() = file.isFile && file.length() == length && file.lastModified() == modified
}

internal suspend fun loadDubSource(video: SavedVideo): DubSource = withContext(Dispatchers.IO) {
    val translated = video.subtitleFiles["target"]?.let(::File)?.takeIf(File::isFile)
    val file = translated ?: video.subtitleFiles["orig"]?.let(::File)?.takeIf(File::isFile)
        ?: throw DubFailure(DubIssue.NO_SUBTITLES)
    val length = file.length()
    if (length > 8L * 1024 * 1024) throw DubFailure(DubIssue.TOO_LARGE)
    val modified = file.lastModified()
    val duration = video.durationSec?.takeIf { it.isFinite() && it > 0 } ?: readLocalDuration(video)
    val plan = planDub(SrtCodec.parse(file), duration)
    if (plan.repaired > 0 || plan.skipped > 0)
        DiagLog.log("dub", "subtitle file: ${plan.repaired} lines had no usable end time and got one from their text, " +
            "${plan.skipped} had no start time and were left out")
    DubSource(plan, video.subtitleTargetLang.takeIf { translated != null },
        translated != null, file, length, modified).also { if (!it.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED) }
}

private fun readLocalDuration(video: SavedVideo): Double? {
    if (video.kind == MediaKind.HLS || video.kind == MediaKind.DASH) return null
    val file = File(video.localPath)
    if (!file.isAbsolute || !file.isFile || file.extension.lowercase() in setOf("m3u8", "mpd")) return null
    return runCatching {
        val media = MediaMetadataRetriever()
        try {
            media.setDataSource(file.path)
            media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }?.div(1000.0)
        } finally { media.release() }
    }.getOrNull()
}

private fun ShortArray.withoutEnginePadding(): ShortArray {
    val first = indexOfFirst { it != 0.toShort() }
    if (first < 0) return ShortArray(0)
    val last = indexOfLast { it != 0.toShort() }
    // Strip only zeros, and keep a few ms either side to avoid shaving off quiet phonemes.
    val from = (first - DUB_SAMPLE_RATE / 125).coerceAtLeast(0)
    val to = (last + 1 + DUB_SAMPLE_RATE / 125).coerceAtMost(size)
    return if (from == 0 && to == size) this else copyOfRange(from, to)
}

private class SonicScratch {
    val processor = SonicAudioProcessor()
    val input: ByteBuffer = ByteBuffer.allocate(16_384).order(ByteOrder.nativeOrder())
    val buffer = ByteArray(16_384)
}

private val sonicScratch = ThreadLocal.withInitial { SonicScratch() }

private fun sonic(samples: ShortArray, rate: Int, speed: Float, check: () -> Unit): ShortArray {
    if (rate == DUB_SAMPLE_RATE && speed == 1f) return samples
    val scratch = sonicScratch.get()!!
    val sonic = scratch.processor
    sonic.setOutputSampleRateHz(DUB_SAMPLE_RATE)
    sonic.setSpeed(speed)
    sonic.configure(AudioProcessor.AudioFormat(rate, 1, C.ENCODING_PCM_16BIT))
    sonic.flush()
    val input = scratch.input
    val buffer = scratch.buffer
    val result = ByteArrayOutputStream(((samples.size * (DUB_SAMPLE_RATE.toDouble() / rate) / speed) * 2).toInt().coerceAtLeast(16))
    fun drain() {
        val raw = sonic.output
        while (raw.hasRemaining()) {
            val count = minOf(buffer.size, raw.remaining())
            raw.get(buffer, 0, count)
            result.write(buffer, 0, count)
        }
    }
    var start = 0
    try {
        while (start < samples.size) {
            check()
            input.clear()
            val count = minOf(input.capacity() / 2, samples.size - start)
            input.asShortBuffer().put(samples, start, count)
            input.limit(count * 2)
            sonic.queueInput(input)
            drain()
            start += count
        }
        sonic.queueEndOfStream()
        drain()
        val shorts = ByteBuffer.wrap(result.toByteArray()).order(ByteOrder.nativeOrder()).asShortBuffer()
        return ShortArray(shorts.remaining()).also { shorts.get(it) }
    } finally { sonic.reset() }
}

private const val MAX_GAP_FRAMES = DUB_SAMPLE_RATE * 5L / 4L // about 1.25 seconds

private fun prepareSpeech(pcm: SpeechPcm, line: Int, check: () -> Unit): ShortArray =
    sonic(pcm.samples, pcm.rate, 1f, check).withoutEnginePadding().also {
        if (it.isEmpty()) throw DubFailure(DubIssue.SYNTHESIS, line)
    }

/** Natural speed when it fits, pitch-preserving speed-up when short on space, never cut a line. */
private fun tryFitSpeech(spoken: ShortArray, frames: Int, check: () -> Unit, maxSpeed: Float = 2.05f): ShortArray? {
    if (frames <= 0) return null
    if (spoken.size <= frames) return spoken
    val factor = spoken.size / frames.toFloat()
    if (factor > maxSpeed) return null
    for (speed in listOf((factor * 1.006f).coerceAtMost(maxSpeed), (factor * 1.035f).coerceAtMost(maxSpeed), maxSpeed).distinct()) {
        val fitted = sonic(spoken, DUB_SAMPLE_RATE, speed, check).withoutEnginePadding()
        if (fitted.isNotEmpty() && fitted.size <= frames) return fitted
    }
    return null
}

internal fun fitSpeech(pcm: SpeechPcm, frames: Int, line: Int, check: () -> Unit = {}): ShortArray =
    tryFitSpeech(prepareSpeech(pcm, line, check), frames, check) ?: throw DubFailure(DubIssue.CUE_TOO_LONG, line)

internal data class DubRenderReport(val fittedInGap: Int, val skipped: List<Int>, val unspoken: List<Int> = emptyList(),
                                    /** Why lines were left unspoken (engine failure text) and how many lines each reason covers. */
                                    val reasons: Map<String, Int> = emptyMap(),
                                    /** Lines squeezed by more than [FAST_SPEEDUP] to fit their time, and the largest squeeze (1 = none). */
                                    val fast: Int = 0, val fastest: Float = 1f,
                                    /** Line number -> how much it was sped up, for the lines above [FAST_SPEEDUP]; the next wording round shortens these. */
                                    val fastLines: Map<Int, Float> = emptyMap(),
                                    /** Covered caption and actual rendered audio, in half-open ms pairs. */
                                    val spokenMs: List<Long> = emptyList())

/** A voice sped up more than this sounds hurried: the number of such lines is logged after each render. */
internal const val FAST_SPEEDUP = FitPolicy.COMFORT_SPEEDUP

internal fun checkDubSpace(directory: File, plan: DubPlan) {
    if (directory.usableSpace < plan.frames * 2 + 16L * 1024 * 1024) throw DubFailure(DubIssue.DISK)
}

/** Render at exact starts. Borrow only unused gap, and allow a missing cue only if the caller explicitly agrees. */
internal suspend fun renderDub(plan: DubPlan, output: File, scratch: File,
                               synthesize: suspend (DubLine, File) -> SpeechPcmHint,
                               preferNaturalPacing: Boolean = false,
                               cinematic: Map<Int, LineFx> = emptyMap(),
                               maxSpeed: Float = 2.05f,
                               onUnfittable: suspend (Int) -> Boolean = { false },
                               progress: suspend (Int, Int) -> Unit = { _, _ -> }): DubRenderReport {
    val context = currentCoroutineContext()
    val check: () -> Unit = { context.ensureActive() }
    val skipped = mutableListOf<Int>()
    val unspoken = mutableListOf<Int>()
    val reasons = linkedMapOf<String, Int>()
    var fittedInGap = 0
    var fast = 0
    var fastest = 1f
    val fastLines = linkedMapOf<Int, Float>()
    val spokenMs = mutableListOf<Long>()
    try {
        checkDubSpace(output.absoluteFile.parentFile ?: throw DubFailure(DubIssue.DISK), plan)
        RandomAccessFile(output, "rw").use { sink ->
            val timeline = TimedDubWav(sink, plan.frames, check)
            var reservedEnd = 0L
            progress(0, plan.lines.size)
            plan.lines.forEachIndexed { i, line ->
                check()
                val hint = try { synthesize(line, scratch) }
                catch (e: SkipDubLine) { unspoken += line.number; reasons.merge(e.reason, 1, Int::plus); progress(i + 1, plan.lines.size); return@forEachIndexed }
                val pcm = try { readSpeechWav(scratch, hint, check) }
                catch (e: DubFailure) { throw DubFailure(e.issue, line.number) }
                // One silent or empty voice result must not end the whole render: the line is left unspoken, reported, and retried later.
                val prepared = try { prepareSpeech(pcm, line.number, check) }
                catch (e: DubFailure) {
                    if (e.issue != DubIssue.SYNTHESIS) throw e
                    unspoken += line.number; reasons.merge("silent speech", 1, Int::plus)
                    DiagLog.log("dub", "render: line ${line.number} came back silent, left unspoken")
                    progress(i + 1, plan.lines.size); return@forEachIndexed
                }
                // Every voice at the same speech level (part of the cinematic switch); the acting gain below is then relative to it.
                val speech = if (cinematic.isNotEmpty()) DubLevel.apply(prepared) else prepared
                val next = plan.lines.getOrNull(i + 1)?.start ?: plan.frames
                val endWithGap = if (reservedEnd <= line.end) {
                    minOf(next, plan.frames, line.end + MAX_GAP_FRAMES).coerceAtLeast(line.end)
                } else line.end
                val gapFrames = (endWithGap - line.start).toInt()
                // Natural voices can use the same bounded silence first to avoid squeezing their pace.
                val fx = cinematic[line.number]
                // Lip-sync nudge: start where the original mouth really starts, only if the speech still fits.
                var shift = (fx?.shiftFrames ?: 0).coerceAtLeast(0)
                fun fit(room: Int): ShortArray? = if (preferNaturalPacing) tryFitSpeech(speech, room, check, maxSpeed) else
                    tryFitSpeech(speech, minOf(line.frames, room), check, maxSpeed)
                        ?: if (endWithGap > line.end) tryFitSpeech(speech, room, check, maxSpeed) else null
                // The actor already talks when the cue starts: start the voice there too, inside silence nobody uses.
                val lead = if ((fx?.shiftFrames ?: 0) < 0) minOf(-(fx!!.shiftFrames).toLong(), FitPolicy.freeBefore(line.start, reservedEnd)).toInt() else 0
                var fitted = if (shift > 0) fit(gapFrames - shift) else null
                if (fitted == null) { shift = 0; fitted = fit(gapFrames + lead) }
                // A line that would be hurried (or cannot fit at all) may start a little earlier, inside silence nobody uses.
                var early = if (shift == 0 && fitted != null) lead else 0
                if (preferNaturalPacing && shift == 0) {
                    val current = fitted
                    val squeeze = if (current == null) Float.MAX_VALUE else speech.size / current.size.coerceAtLeast(1).toFloat()
                    if (squeeze > FitPolicy.COMFORT_SPEEDUP) {
                        val pre = FitPolicy.preRoll(speech.size, gapFrames + early, FitPolicy.freeBefore(line.start, reservedEnd) - early)
                        if (pre > 0) fit(gapFrames + early + pre)?.let { fitted = it; early += pre }
                    }
                }
                // Mouth sync: make the voice end where the actor's voice ends (a small slow-down or speed-up, never a big one).
                val current = fitted
                if (current != null && fx != null && fx.voicedFrames > 0) {
                    val room = (gapFrames - shift + early).coerceAtLeast(1)
                    MouthSync.speedFor(current.size, fx.voicedFrames, room)?.let { speed ->
                        val retimed = try { sonic(current, DUB_SAMPLE_RATE, speed, check).withoutEnginePadding() }
                            catch (e: CancellationException) { throw e } catch (e: Exception) { current }
                        if (retimed.isNotEmpty() && retimed.size <= room && speech.size / retimed.size.toFloat() <= maxSpeed) fitted = retimed
                    }
                }
                if (fitted == null) {
                    if (!onUnfittable(line.number)) throw DubFailure(DubIssue.CUE_TOO_LONG, line.number)
                    check()
                    skipped += line.number
                } else {
                    val at = line.start + shift - early
                    val styled = if (fx == null) fitted else try {
                        CinematicFx.apply(fitted, fx, (plan.frames - at - fitted.size).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
                    } catch (e: Exception) { fitted }
                    timeline.add(at, styled)
                    // Protect the entire replaced caption AND any actual early/late speech or effects.
                    // Do not claim arbitrary unused gap as speech, and never advertise skipped cues.
                    spokenMs += minOf(line.start, at).coerceAtLeast(0L) * 1000 / DUB_SAMPLE_RATE
                    spokenMs += (minOf(plan.frames, maxOf(line.end, at + styled.size)) * 1000 + DUB_SAMPLE_RATE - 1) / DUB_SAMPLE_RATE
                    if (at + fitted.size > line.end) fittedInGap++
                    val squeeze = speech.size / fitted.size.coerceAtLeast(1).toFloat()
                    if (squeeze > FAST_SPEEDUP) { fast++; fastLines[line.number] = squeeze }
                    if (squeeze > fastest) fastest = squeeze
                }
                reservedEnd = maxOf(reservedEnd, line.end, line.start + shift - early + (fitted?.size ?: 0))
                progress(i + 1, plan.lines.size)
            }
            if (unspoken.size == plan.lines.size) throw DubFailure(DubIssue.SYNTHESIS, unspoken.firstOrNull())
            if (skipped.size + unspoken.size == plan.lines.size) throw DubFailure(DubIssue.CUE_TOO_LONG, skipped.firstOrNull())
            timeline.finish()
        }
        return DubRenderReport(fittedInGap, skipped.toList(), unspoken.toList(), reasons.toMap(), fast, fastest, fastLines.toMap(), spokenMs.toList())
    } finally { scratch.delete() }
}

internal sealed interface DubSelection {
    class Device(val voice: DubVoice, val preferredEngine: String?) : DubSelection
    class Azure(val voice: DubVoice, val config: AzureDubConfig) : DubSelection
    class NeuralLocal(val voice: DubVoice, val cast: LocalNeuralCast? = null, val previewSpeaker: Int? = null,
                      val egyptianModel: EgyptianTtsModel? = null) : DubSelection
    class Gemini(val session: GeminiDubSession, val api: GeminiDubApi, val options: GeminiOptions,
                 val fallback: GeminiSpeechFallback? = null,
                 /** The phone's own offline voice: the last engine tried for a line when Groq and Edge both fail. */
                 val deviceVoice: DubVoice? = null, val deviceEngine: String? = null,
                 /** Set when the user chose to wait and retry Gemini (instead of switching voices) when its quota runs out. */
                 val quotaWait: GeminiQuotaWait? = null) : DubSelection
}

private suspend fun renderWithEngine(context: Context, plan: DubPlan, selection: DubSelection, output: File,
                                     cinematic: Map<Int, LineFx> = emptyMap(),
                                     onUnfittable: suspend (Int) -> Boolean = { false },
                                     progress: suspend (Int, Int) -> Unit = { _, _ -> },
                                     videoId: String? = null): DubRenderReport = withContext(Dispatchers.IO) {
    suspend fun render(renderPlan: DubPlan = plan, limit: Float = 2.05f,
                       allowSkip: suspend (Int) -> Boolean = onUnfittable,
                       reportProgress: suspend (Int, Int) -> Unit = progress,
                       synthesize: suspend (DubLine, File) -> SpeechPcmHint): DubRenderReport {
        val scratch = File.createTempFile("kadr-cue-", ".wav", context.cacheDir)
        return renderDub(renderPlan, output, scratch, synthesize, preferNaturalPacing = selection !is DubSelection.Device,
            cinematic = cinematic, maxSpeed = limit, onUnfittable = allowSkip, progress = reportProgress)
    }
    suspend fun local(voice: DubVoice, engineId: String?, variant: ((DubLine) -> String)? = null,
                      synthesize: suspend (DubLine, File) -> SpeechPcmHint): DubRenderReport {
        val takes = videoId?.takeUnless { voice.network }?.let { LocalDubTakes.forVideo(context.cacheDir, it, voice, engineId) }
        return render { line, scratch -> takes?.get(line, scratch, variant?.invoke(line).orEmpty(), synthesize) ?: synthesize(line, scratch) }
    }
    when (selection) {
        is DubSelection.Device -> AndroidDubEngine.use(context) { engine ->
            engine.select(selection.voice, selection.preferredEngine)
            local(selection.voice, selection.preferredEngine, synthesize = engine::synthesize)
        }
        is DubSelection.NeuralLocal -> {
            val voice = selection.voice
            val model = selection.egyptianModel
            val cast = selection.cast
            if (cast != null && !cast.covers(plan)) throw DubFailure(DubIssue.SOURCE_CHANGED)
            val requiredSlots = plan.lines.map { cast?.voiceFor(it.number) ?: voice.id }.toSet()
            val refs = if (model == null) {
                if (!SupertonicModel.isReady(context)) throw DubFailure(DubIssue.NEEDS_DOWNLOAD)
                if (SupertonicText.catalog(true).resolve(voice.tag, voice.id, false) == null) throw DubFailure(DubIssue.VOICE_CHANGED)
                emptyMap()
            } else {
                if (voice.language != "ar") throw DubFailure(DubIssue.VOICE_CHANGED)
                if (!egyptianRuntimePresent(context) || !EgyptianTtsModels(context).ready(model))
                    throw DubFailure(DubIssue.NEEDS_DOWNLOAD)
                val bank = EgyptianVoiceBank(context.noBackupFilesDir)
                // Snapshot references before starting: changing a slot cannot alter the speaker mid-video.
                requiredSlots.associateWith { bank.load(it) ?: throw DubFailure(DubIssue.VOICE_CHANGED) }
            }
            val identity = if (cast == null) voice else voice.copy(id = "multi-cast")
            val localEngine: SupertonicVoice = if (model == null) SupertonicRemote(context) else EgyptianRemote(context, model, refs)
            localEngine.use { engine ->
                val phrasing = LocalNeuralPhrasing.build(plan, cast)
                // The preparation and room calculation affect generated samples, so old takes must not be reused.
                val engineKey = model?.let { "${it.id}-phrasing-v1-steps16" } ?: "supertonic-3-phrasing-v2"
                val takes = videoId?.let { LocalDubTakes.forVideo(context.cacheDir, it, identity, engineKey) }
                suspend fun neural(run: LocalNeuralPhrasing): DubRenderReport {
                    val slots = run.plan.lines.mapIndexed { i, line -> line.number to DubFit.allowedSeconds(run.plan, i) }.toMap()
                    val counts = run.plan.lines.runningFold(0) { count, line -> count + run.originals(line.number).size }
                    val result = render(run.plan, limit = FitPolicy.COMFORT_SPEEDUP,
                        allowSkip = { cue -> if (run.originals(cue).size > 1) true else onUnfittable(cue) },
                        reportProgress = { done, _ -> progress(counts[done], plan.lines.size) }) { line, scratch ->
                        val id = cast?.voiceFor(line.number) ?: voice.id
                        val slot = slots.getValue(line.number)
                        val text = SupertonicText.dialogue(line.text)
                        if (text.isBlank()) throw SkipDubLine(line.number, "non-speech caption")
                        suspend fun speak(cue: DubLine, file: File): SpeechPcmHint {
                            val job = currentCoroutineContext()
                            try {
                                val prepared = if (model == null) SupertonicText.prepare(text, voice.language) else EgyptianText.prepare(text)
                                if (prepared.isBlank()) throw SkipDubLine(cue.number, "non-speech caption")
                                engine.speak(prepared, id, file,
                                    check = { job.ensureActive() }, slotSeconds = slot)
                            } catch (e: CancellationException) { throw e }
                            catch (e: SkipDubLine) { throw e }
                            catch (e: SupertonicProcessDied) { throw DubFailure(DubIssue.OFFLINE_CRASH, cue.number) }
                            catch (e: Exception) { DiagLog.log("dub", "local neural voice failed on cue ${cue.number}", e); throw DubFailure(DubIssue.SYNTHESIS, cue.number) }
                            return SpeechPcmHint.HEADER
                        }
                        val variant = if (model == null) "$id|$slot" else "$id|$slot|${refs.getValue(id).fingerprint}"
                        takes?.get(line, scratch, variant, ::speak) ?: speak(line, scratch)
                    }
                    val fast = result.fastLines.flatMap { (n, squeeze) -> run.originals(n).map { it to squeeze } }.toMap()
                    return result.copy(skipped = result.skipped.flatMap(run::originals),
                        unspoken = result.unspoken.flatMap(run::originals), fast = fast.size, fastLines = fast)
                }
                if (phrasing.merged) {
                    DiagLog.log("dub", "local neural phrasing: ${plan.lines.size} cues in ${phrasing.plan.lines.size} phrases")
                    val merged = try { neural(phrasing) }
                        catch (e: DubFailure) { if (e.issue != DubIssue.CUE_TOO_LONG && e.issue != DubIssue.SYNTHESIS) throw e; null }
                    val grouped = phrasing.members.values.filter { it.size > 1 }.flatten().toSet()
                    if (merged != null && (merged.skipped + merged.unspoken).none { it in grouped }) merged
                    else {
                        DiagLog.log("dub", "local neural phrasing: a combined phrase did not fit; retrying individual cues")
                        neural(LocalNeuralPhrasing.build(plan, null))
                    }
                } else neural(phrasing)
            }
        }
        is DubSelection.Azure -> {
            val engine = AzureDubEngine(selection.config)
            render { line, scratch -> engine.synthesize(selection.voice, line, scratch) }
        }
        is DubSelection.Gemini -> {
            val chain = selection.fallback as? ChainedSpeechFallback
            val voice = selection.deviceVoice
            suspend fun gemini() = render { line, scratch ->
                selection.session.synthesize(selection.api, selection.options, line, scratch, selection.fallback, selection.quotaWait)
            }
            if (chain == null || voice == null) gemini() else {
                var started = false
                try {
                    AndroidDubEngine.use(context) { engine ->
                        engine.select(voice, selection.deviceEngine)
                        chain.device = DeviceSpeechFallback(engine)
                        started = true
                        try { gemini() } finally { chain.device = null }
                    }
                } catch (e: DubFailure) { if (started) throw e else gemini() }
            }
        }
    }
}

internal suspend fun auditionDub(context: Context, source: DubSource, selection: DubSelection, output: File) =
    retryOnReassign { auditionDubOnce(context, source, selection, output) }

private suspend fun auditionDubOnce(context: Context, source: DubSource, selection: DubSelection, output: File) {
    withContext<Unit>(Dispatchers.IO) {
        if (!source.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED)
        val plan = if (selection is DubSelection.Gemini) {
            selection.session.checkSource(source)
            selection.session.plan(selection.options, preview = true)
        } else if (selection is DubSelection.NeuralLocal && selection.cast != null) {
            selection.cast.preview(source.plan, selection.previewSpeaker)
        } else source.plan.preview()
        renderWithEngine(context, plan, selection, output)
        if (selection is DubSelection.Gemini) selection.session.checkSource(source)
    }
}

internal suspend fun saveDub(context: Context, library: LibraryStore, video: SavedVideo, source: DubSource, selection: DubSelection,
                             onUnfittable: suspend (Int) -> Boolean, progress: suspend (Int, Int) -> Unit,
                             cinematic: Boolean = false): DubRenderReport =
    retryOnReassign { saveDubOnce(context, library, video, source, selection, onUnfittable, progress, cinematic) }

private suspend fun saveDubOnce(context: Context, library: LibraryStore, video: SavedVideo, source: DubSource, selection: DubSelection,
                                onUnfittable: suspend (Int) -> Boolean, progress: suspend (Int, Int) -> Unit,
                                cinematic: Boolean): DubRenderReport {
    val duration = source.plan.frames.toDouble() / DUB_SAMPLE_RATE
    fun info(voice: DubVoice) = DubbedInfo(voice.provider.id, voice.id, voice.tag, System.currentTimeMillis(), duration)
    val metadata = when (selection) {
        is DubSelection.Device -> info(selection.voice)
        is DubSelection.Azure -> info(selection.voice)
        is DubSelection.NeuralLocal -> {
            val identity = if (selection.cast == null) selection.voice else selection.voice.copy(id = "multi-cast")
            info(selection.egyptianModel?.let { identity.copy(id = "${it.id}|${identity.id}") } ?: identity)
        }
        is DubSelection.Gemini -> DubbedInfo(DubProvider.GEMINI.id, "scene-cast", selection.options.language ?: source.language ?: "auto",
            System.currentTimeMillis(), duration)
    }
    // Lines left undubbed (too tight, or no engine could speak them) keep their original audio: the player un-mutes it there.
    return publishDub<DubRenderReport>(library, video, source, metadata, infoOf = { report ->
        // Always save where the dub speaks, so the player can keep the original (music, effects) up everywhere else.
        metadata.copy(spokenMs = report.spokenMs)
    }) { staged ->
        val plan = if (selection is DubSelection.Gemini) {
            selection.session.checkSource(source)
            selection.session.plan(selection.options, preview = false)
        } else source.plan
        DiagLog.log("dub", "render: plan ready, ${plan.lines.size} lines")
        val fxStart = System.currentTimeMillis()
        // Reading the original sound must not hold the dub: after 2 minutes it is skipped (the voices are then not shaped to the room).
        val fx = if (cinematic) (kotlinx.coroutines.withTimeoutOrNull(120_000L) { CinematicAnalysis.profile(context, video, plan) }
            ?: run { DiagLog.log("dub", "cinematic analysis: no answer in 2 min, skipped"); emptyMap() }) else emptyMap()
        DiagLog.log("dub", "render: effects ready in ${(System.currentTimeMillis() - fxStart) / 1000} s")
        DiagLog.log("dub", "render: started, ${plan.lines.size} lines, ${duration.toInt()} s")
        val report = try {
            val began = System.currentTimeMillis()
            renderWithEngine(context, plan, selection, staged, fx, onUnfittable, progress = { done, total ->
                // One line in the log every 25 lines: shows whether a long render is moving and how fast.
                if (done % 25 == 0 && done > 0) DiagLog.log("dub", "render: $done of $total lines, ${(System.currentTimeMillis() - began) / 1000} s")
                progress(done, total)
            }, videoId = video.id)
        } catch (e: CancellationException) {
            DiagLog.log("dub", "render: cancelled"); throw e
        } catch (e: Exception) {
            DiagLog.log("dub", "render: failed — ${e::class.java.simpleName}: ${e.message?.take(120)}" + ((e as? DubFailure)?.line?.let { " (line $it)" } ?: "")); throw e
        }
        if (selection is DubSelection.Gemini) selection.session.checkSource(source)
        // How the render ended and whether the track is really audible (size, loudest sample), so a silent dub shows in the log.
        val peak = runCatching { wavPeak(staged) }.getOrDefault(-1)
        DiagLog.log("dub", "render: finished, ${plan.lines.size - report.skipped.size - report.unspoken.size} of ${plan.lines.size} lines spoken, " +
            "skipped ${report.skipped.size}, unspoken ${report.unspoken.size}, file ${staged.length() / 1024} KB, loudest sample $peak of 32767")
        DiagLog.log("dub", "pace: ${report.fast} lines sped up more than ${FAST_SPEEDUP}x to fit, fastest ${"%.2f".format(report.fastest)}x")
        DubFast.save(context, video.id, plan, report.fastLines)
        report
    }
}

/** The library only sees a fully built track; errors and cancellation leave its previous track in place. */
/**
 * Builds a track from only the lines already saved, so the video can be played, dubbed where ready and original
 * elsewhere, while the rest is still being generated. Returns false when nothing could be attached.
 */
internal suspend fun savePartialDub(library: LibraryStore, video: SavedVideo, source: DubSource, session: GeminiDubSession,
                                    options: GeminiOptions): Boolean {
    val plan = session.plan(options, preview = false)
    if (plan.lines.none { session.hasStoredSpeech(options, it) }) return false
    val base = DubbedInfo(DubProvider.GEMINI.id, "scene-cast", options.language ?: source.language ?: "auto",
        System.currentTimeMillis(), source.plan.frames.toDouble() / DUB_SAMPLE_RATE, partial = true)
    return try {
        publishDub<DubRenderReport>(library, video, source, base, infoOf = { report ->
            base.copy(spokenMs = report.spokenMs)
        }) { staged ->
            renderDub(plan, staged, File(staged.path + ".scratch"), { line, out ->
                session.storedSpeech(options, line, out) ?: throw SkipDubLine(line.number, "pending")
            }, onUnfittable = { true })
        }
        true
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }
}

/** (start, end) pairs in ms of every line that was dubbed, ending where its speech may spill into the gap at most. */
internal fun spokenRangesMs(plan: DubPlan, missing: List<Int>): List<Long> {
    val out = mutableListOf<Long>()
    plan.lines.forEachIndexed { i, line ->
        if (line.number in missing) return@forEachIndexed
        val next = plan.lines.getOrNull(i + 1)?.start ?: plan.frames
        val end = minOf(next, plan.frames, line.end + MAX_GAP_FRAMES).coerceAtLeast(line.end)
        out += line.start * 1000 / DUB_SAMPLE_RATE; out += end * 1000 / DUB_SAMPLE_RATE
    }
    return out
}

internal suspend fun <T> publishDub(library: LibraryStore, video: SavedVideo, source: DubSource, info: DubbedInfo,
                                    infoOf: ((T) -> DubbedInfo)? = null,
                                    render: suspend (File) -> T): T = withContext(Dispatchers.IO) {
    if (!source.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED)
    val dir = File(library.dubsDir, video.id)
    if (dir.canonicalFile.parentFile != library.dubsDir.canonicalFile || (!dir.isDirectory && !dir.mkdirs())) {
        throw DubFailure(DubIssue.DISK)
    }
    val staged = File.createTempFile("kadr-dub-", ".part", dir)
    val result = File(dir, "dub-${UUID.randomUUID()}.wav")
    var attached = false
    try {
        val report = render(staged)
        currentCoroutineContext().ensureActive()
        if (!source.stillExists()) throw DubFailure(DubIssue.SOURCE_CHANGED)
        if (!staged.renameTo(result)) throw DubFailure(DubIssue.DISK)
        val old = library.attachDub(video, result, (infoOf?.invoke(report) ?: info).copy(createdAt = System.currentTimeMillis()))
            ?: throw DubFailure(DubIssue.SOURCE_CHANGED)
        attached = true
        // Clean only a previous audio file owned by this video's dubbing folder, after the index is committed.
        old.dubbedAudioPath?.let { path -> runCatching {
            File(path).takeIf { it.canonicalFile.parentFile == dir.canonicalFile && it != result }?.delete()
        } }
        report
    } finally {
        staged.delete()
        if (!attached) result.delete()
    }
}

/** Loudest 16-bit sample of a PCM wav (header skipped), read in chunks. */
internal fun wavPeak(file: File): Int {
    var peak = 0
    file.inputStream().buffered().use { input ->
        input.skip(44)
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf); if (n <= 0) break
            var i = 0
            while (i + 1 < n) {
                val v = Math.abs(((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt())
                if (v > peak) peak = v
                i += 2
            }
        }
    }
    return peak
}
