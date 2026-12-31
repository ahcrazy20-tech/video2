package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.dubbing.withSpelledNumbers
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Steps of a dub that the dubbing sheet and the headless dub (night queue, autopilot, upgrade) both run. They used to be two
 * copies that had to be kept in sync by hand, and one drifted (the night dub spoke the unreworded translation). Both call these now.
 */
internal object DubSteps {
    /** A language model that never answers must not hold a dub: after this long the wording saved by earlier runs is used. */
    private const val WORDING_STEP_TIMEOUT_MS = 4 * 60_000L

    /** Gemini speech models allow 3 requests a minute per key (measured), so each parallel lane sends one every ~20 s. */
    private const val LANE_PACE_MS = 20_500L
    private const val PREFETCH_ROUNDS = 2

    /** A second render for lines no engine could speak waits this long, so the per-minute limits pass. */
    const val AUTO_REPAIR_WAIT_MS = 65_000L

    /**
     * The spoken script (rewrite + meaning check) and the shortening of lines that cannot fit, in that order, over [source].
     * With [online] false only wording saved by earlier runs is applied and no model is asked (a fully local dub, an upgrade run).
     * [spellNumbers]: a fully local dub has no language model to write numbers out, so it is done here and the lengths measured
     * afterwards are the spoken lengths. [trail] gets a short label before each step (crash breadcrumbs).
     * Returns the source with the final plan; every voice, the speaker notes and the render must use that one.
     */
    suspend fun wording(ctx: Context, app: Video2Application, video: SavedVideo, source: DubSource, online: Boolean,
                        spellNumbers: Boolean = false, egyptianNumbers: Boolean = false, trail: (String) -> Unit = {}): DubSource {
        val origTrack = video.subtitleFiles["orig"]?.let(::File)
        val scriptOn = app.settings.dubScript.first(); val checkOn = app.settings.dubMeaningCheck.first()
        val background = app.translations.dubBackground(video.id, video.title, source.language ?: "ar")
        trail("script pass (online: $online)")
        val scripted = timedStep("script pass") {
            (if (!online) null else withTimeoutOrNull(WORDING_STEP_TIMEOUT_MS) {
                DubScriptPass.apply(ctx, app.translations, video.id, source, source.plan, origTrack, scriptOn, checkOn, background = background)
            }) ?: DubScriptPass.apply(ctx, app.translations, video.id, source, source.plan, origTrack, scriptOn, checkOn, cacheOnly = true, background = background)
        }
        val spelled = if (spellNumbers) scripted.withSpelledNumbers(source.language, egyptian = egyptianNumbers) else scripted
        trail("shorten")
        val shortened = timedStep("shorten") {
            (if (!online) null else withTimeoutOrNull(WORDING_STEP_TIMEOUT_MS) {
                DubShorten.apply(ctx, app.translations, video.id, source, spelled)
            }) ?: DubShorten.apply(ctx, app.translations, video.id, source, spelled, cacheOnly = true)
        }
        return source.copy(plan = shortened)
    }

    /**
     * Speech lines on several (key, model) lanes at once, saved as they finish, so the in-order render finds them ready. Lines that
     * failed or never reached a lane (a split batch, a lane that died) are tried again on every key and model that is still usable.
     * Does nothing with fewer than two lanes. [onProgress] runs after each finished request.
     */
    suspend fun prefetch(selection: DubSelection.Gemini, pool: GeminiKeyPool, settings: TtsSettings, projects: List<String?>,
                         onProgress: suspend (TtsProgress) -> Unit) {
        // The dub sheet runs on the main thread: listing the missing lines, cutting each batch into lines and writing every saved
        // recording happened there, between frames. Off it, the screen keeps moving while the voices arrive.
        withContext(Dispatchers.IO) { prefetchLanes(selection, pool, settings, projects, onProgress) }
    }

    /** The voices of every lane, timed as one step (the `time:` line says how long the whole voice part took). */
    private suspend fun prefetchLanes(selection: DubSelection.Gemini, pool: GeminiKeyPool, settings: TtsSettings, projects: List<String?>,
                                      onProgress: suspend (TtsProgress) -> Unit) =
        timedStep("Gemini voices (all lanes)") { prefetchLanesBody(selection, pool, settings, projects, onProgress) }

    private suspend fun prefetchLanesBody(selection: DubSelection.Gemini, pool: GeminiKeyPool, settings: TtsSettings, projects: List<String?>,
                                          onProgress: suspend (TtsProgress) -> Unit) {
        val lanes = buildTtsLanes(selection.api.keyCount, settings) { projects.getOrNull(it) }
        if (lanes.size < 2) return
        val scheduler = TtsScheduler(lanes, settings, paceMs = LANE_PACE_MS,
            park = { lane, until -> pool.parkLane(lane.key, lane.model.id, until) },
            parked = { lane -> !pool.isLaneAvailable(lane.key, lane.model.id) },
            projectOf = { projects.getOrNull(it) }, trace = { DiagLog.log("dub", it) })
        DiagLog.log("dub", "tts: ${lanes.size} lanes on ${selection.api.keyCount} keys")
        repeat(PREFETCH_ROUNDS) {
            val outcome = selection.session.prefetchSpeech(selection.api, selection.options, scheduler, onProgress) ?: return@repeat
            if (outcome.done.isEmpty() || (outcome.failed.isEmpty() && outcome.leftover.isEmpty())) return
        }
    }

    /**
     * One render, and when some lines could not be spoken by any engine ([repair] true) a second one after a minute: finished lines
     * are saved, so only the missing ones cost requests. A failed second pass keeps the first report (the dub it saved stays).
     * [onWaiting] gets the number of lines left before the wait.
     */
    suspend fun renderWithRepair(repair: Boolean, onWaiting: (Int) -> Unit = {}, waitMs: Long = AUTO_REPAIR_WAIT_MS,
                                 render: suspend () -> DubRenderReport): DubRenderReport {
        var report = timedStep("render") { render() }
        if (repair && report.unspoken.isNotEmpty()) {
            onWaiting(report.unspoken.size)
            delay(waitMs)
            report = try { timedStep("repair render") { render() } } catch (e: CancellationException) { throw e }
            catch (e: Exception) { DiagLog.log("dub", "automatic repair pass failed", e); report }
        }
        return report
    }
}
