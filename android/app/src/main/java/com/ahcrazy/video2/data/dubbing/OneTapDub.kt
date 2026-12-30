package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.dubbing.CaptionWait
import com.ahcrazy.video2.core.dubbing.OneTapPlan
import com.ahcrazy.video2.core.model.RefinerProvider
import com.ahcrazy.video2.core.model.STTProvider
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.core.model.TranslatorProvider
import com.ahcrazy.video2.core.util.ArabicStyle
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.JobNotifier
import com.ahcrazy.video2.data.KeepAlive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** What happened when the user asked for a one-tap dub. */
enum class OneTapResult { STARTED, ALREADY_RUNNING, NEEDS_FIRST_DUB, NO_VIDEO }

/**
 * "Dub this video now": one tap runs the whole chain in the background with the options of the user's last Gemini dub: transcribe and
 * translate when the video has no translated captions yet (embedded subtitles, speech models, the usual translation chain), then the
 * same headless dub the night queue runs ([HeadlessDub]). The job lives in [DubBackground] with the foreground keep-alive and the
 * watchdog, like a dub started from the dubbing sheet, so leaving the screen or the app does not stop it.
 */
internal object OneTapDub {
    private const val TRANSLATION_LIMIT_MS = 3 * 3_600_000L
    private val finished = setOf(TranslationPhase.DONE, TranslationPhase.PAUSED, TranslationPhase.CANCELLED, TranslationPhase.FAILED)

    /** The consent to send audio and text to Gemini is given once, with the first Gemini dub; until then a one-tap dub cannot start. */
    fun ready(context: Context): Boolean = HeadlessOptions.load(context) != null

    private class CaptionsStopped(message: String) : Exception(message)

    fun start(context: Context, videoId: String): OneTapResult {
        val ctx = context.applicationContext
        val app = ctx as? Video2Application ?: return OneTapResult.NO_VIDEO
        val video = app.library.byId(videoId) ?: return OneTapResult.NO_VIDEO
        if (DubBackground.isRunning(videoId)) return OneTapResult.ALREADY_RUNNING
        val options = HeadlessOptions.load(ctx) ?: return OneTapResult.NEEDS_FIRST_DUB
        val key = "dub:$videoId"
        DubBackground.start(videoId) {
            try {
                KeepAlive.acquire(ctx, key, "جارٍ دبلجة «${video.title}» في الخلفية")
                DubWatchdog.arm(ctx, videoId, video.title)
                DiagLog.log("dub", "one-tap dub of $videoId started (captions ${if (OneTapPlan.needsTranslation(video.subtitleFiles) { File(it).isFile }) "needed" else "ready"})")
                ensureCaptions(app, video, options.egyptianArabic)
                HeadlessDub.runOwned(ctx, videoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CaptionsStopped) {
                JobNotifier.dubStopped(ctx, video, e.message.orEmpty())
            } catch (e: Exception) {
                DiagLog.log("dub", "one-tap dub of $videoId failed", e)
                // The headless dub tells the user about most failures itself; one that failed before it could (no captions file, no key) is told here.
                JobNotifier.dubStopped(ctx, video, e.message ?: e.javaClass.simpleName)
            } finally {
                KeepAlive.release(ctx, key)
                DubWatchdog.disarm(ctx, videoId)
            }
        }
        return OneTapResult.STARTED
    }

    /** Transcribes and translates the video first when it has no translated captions; waits for that job (or for one already running). */
    private suspend fun ensureCaptions(app: Video2Application, video: SavedVideo, egyptian: Boolean) {
        if (!OneTapPlan.needsTranslation(video.subtitleFiles) { File(it).isFile }) return
        val target = SubLang.of(video.subtitleTargetLang).takeIf { it != SubLang.AUTO } ?: SubLang.AR
        val existing = app.translations.jobs.value.firstOrNull { it.videoId == video.id && it.targetLang == target.code && it.phase !in finished }
        val job = existing ?: withContext(Dispatchers.IO) {
            app.translations.start(video.id, SubLang.AUTO, target, STTProvider.AUTO, RefinerProvider.AUTO, TranslatorProvider.AUTO,
                style = ArabicStyle.of(OneTapPlan.arabicStyleId(egyptian)))
        }
        val deadline = System.currentTimeMillis() + TRANSLATION_LIMIT_MS
        while (true) {
            delay(3_000L)
            val now = app.translations.jobs.value.firstOrNull { it.id == job.id }
            when (OneTapPlan.wait(now?.phase)) {
                CaptionWait.READY -> return
                CaptionWait.STOPPED -> throw CaptionsStopped("الترجمة وقفت قبل الدبلجة" + (now?.message?.takeIf { it.isNotBlank() }?.let { ": ${it.take(120)}" } ?: "") +
                    ". افتح الترجمة وكمّلها وبعدين دوس «دبلج تلقائياً» تاني.")
                CaptionWait.KEEP_WAITING -> if (System.currentTimeMillis() > deadline) throw CaptionsStopped("الترجمة أخدت وقت أطول من اللازم قبل الدبلجة.")
            }
        }
    }
}
