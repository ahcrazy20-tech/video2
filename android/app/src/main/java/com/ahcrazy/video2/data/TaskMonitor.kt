package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.core.model.TranslationMode
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.core.net.UsageStage

internal fun TranslationJob.usageStage(): UsageStage? = when (phase) {
    TranslationPhase.TRANSCRIBING -> UsageStage.TRANSCRIBE
    TranslationPhase.TRANSLATING -> if (progress >= .95) UsageStage.REVIEW else UsageStage.TRANSLATE
    else -> null
}

internal fun TranslationJob.canRecover(workerPresent: Boolean, attempts: Int): Boolean =
    !workerPresent && mode == TranslationMode.CLOUD && attempts in 0 until 3 &&
        phase in setOf(TranslationPhase.QUEUED, TranslationPhase.PREPARING, TranslationPhase.EXTRACTING,
            TranslationPhase.TRANSCRIBING, TranslationPhase.REFINING, TranslationPhase.TRANSLATING)

internal fun taskTime(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return "%02d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
}

enum class TaskWait { PACING, LIMIT, BUSY, PARKED }

internal fun GeminiTranslateEvent.Waiting.description(ar: Boolean): String {
    val why = when (reason) {
        TaskWait.PACING -> if (ar) "تنظيم سرعة الطلبات" else "Request spacing"
        TaskWait.LIMIT -> if (ar) "حد الطلبات المؤقت" else "Temporary rate limit"
        TaskWait.BUSY -> if (ar) "الخدمة مشغولة أو الاتصال انقطع" else "Busy service or interrupted connection"
        TaskWait.PARKED -> if (ar) "كل المسارات في انتظار إعادة المحاولة" else "Waiting for a lane to reopen"
    }
    val engine = if (reason == TaskWait.PARKED) "Gemini" else model
    return "$engine · $why · " + if (ar) "$seconds ثانية" else "${seconds}s"
}

/** Matching active requests are the same work, not a second paid transcription/translation. */
internal fun TranslationJob.sameCloudRequest(other: TranslationJob): Boolean =
    mode == TranslationMode.CLOUD && other.mode == TranslationMode.CLOUD &&
        videoId == other.videoId && sourceLang == other.sourceLang && targetLang == other.targetLang &&
        sttProvider == other.sttProvider && refinerProvider == other.refinerProvider &&
        translatorProvider == other.translatorProvider && arabicStyle == other.arabicStyle &&
        offlineSpeechModel == other.offlineSpeechModel && offlineFastSpeech == other.offlineFastSpeech &&
        offlinePreset == other.offlinePreset
