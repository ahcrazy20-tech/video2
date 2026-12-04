package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.SpeechPcmHint
import com.ahcrazy.video2.core.dubbing.groqSpeechText
import com.ahcrazy.video2.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private const val AZURE_PACE_MS = 3_300L          // the free tier allows about 20 requests a minute
private const val AZURE_RETRIES = 3
private const val AZURE_LIMIT_WAIT_MS = 8_000L
private const val AZURE_REST_MS = 10 * 60_000L     // after a rejected key or an exhausted month: stop trying for a while

/** The Azure Speech settings for the dubbing fallback, or null when no key is saved (never throws). */
internal suspend fun loadAzureSpeechFallbackConfig(settings: AppSettings): AzureDubConfig? = withContext(Dispatchers.IO) {
    try { loadAzureDubConfig(settings) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
}

/**
 * Official Microsoft Azure Neural voices (free tier 0.5M characters a month) as a dubbing engine. Same casting as the other
 * fallbacks: male speakers get a male voice and female speakers a female one (Egyptian Arabic Shakir and Salma first, the
 * same speaker always the same voice and pitch). Lines are paced for the free tier and a limit answer waits and retries;
 * once Azure is rejected or the month is spent it rests, so the next engine in the chain speaks without delay.
 */
internal class AzureSpeechFallback(
    private val engine: AzureDubEngine,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = System::currentTimeMillis,
    private val usage: AzureCharCounter? = null,
    private val onSwitch: suspend () -> Unit = {},
) : GeminiSpeechFallback {
    override var active: Boolean = false
        private set
    private var restUntil = 0L
    private var lastAt = 0L

    override suspend fun activate() {
        if (active) return
        active = true
        onSwitch()
    }

    override suspend fun synthesize(line: DubLine, direction: GeminiDirection, output: File): SpeechPcmHint {
        if (now() < restUntil) throw DubFailure(DubIssue.AZURE_LIMIT, line.number)
        // The free month is nearly spent: let the next engine (Edge) speak instead of burning requests that will be refused.
        if (usage?.exhausted() == true) throw DubFailure(DubIssue.AZURE_LIMIT, line.number)
        val ssml = azureFallbackSsml(direction, line)
        var attempt = 0
        while (true) {
            val wait = AZURE_PACE_MS - (now() - lastAt)
            if (wait > 0) pause(wait)
            lastAt = now()
            try { return engine.synthesizeSsml(ssml, line.number, output).also { usage?.add(groqSpeechText(line.text).length) } }
            catch (e: DubFailure) {
                when (e.issue) {
                    DubIssue.AZURE_AUTH -> { restUntil = now() + AZURE_REST_MS; throw e }
                    DubIssue.AZURE_LIMIT, DubIssue.AZURE_SERVICE, DubIssue.AZURE_NETWORK -> {
                        if (++attempt > AZURE_RETRIES) {
                            if (e.issue == DubIssue.AZURE_LIMIT) restUntil = now() + AZURE_REST_MS
                            throw e
                        }
                        pause(AZURE_LIMIT_WAIT_MS * attempt)
                    }
                    else -> throw e
                }
            }
        }
    }
}

/** SSML for one line with the speaker's own voice (gender, then pitch step) from the same casting the Edge fallback uses. */
internal fun azureFallbackSsml(direction: GeminiDirection, line: DubLine): String {
    val text = groqSpeechText(line.text)
    val code = edgeLanguageOf(text)
    val other = edgeLanguages[code]
    val (voice, locale) = when {
        other != null -> edgeVoiceForLanguage(direction, line.number, other) to other.locale
        else -> {
            val arabic = code == "ar"
            edgeVoiceFor(direction, line.number, arabic) to if (arabic) "ar-EG" else "en-US"
        }
    }
    val delta = toneOf(direction, line)?.prosody()
    val pitch = (voice.pitchHz + (delta?.pitchHz ?: 0)).let { (if (it >= 0) "+" else "") + "${it}Hz" }
    val extra = if (delta == null) "" else " rate='${signedPct(delta.ratePct)}' volume='${signedPct(delta.volumePct)}'"
    return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='$locale'>" +
        "<voice name='${voice.name}'><prosody pitch='$pitch'$extra>${xmlEscape(text)}</prosody></voice></speak>"
}
