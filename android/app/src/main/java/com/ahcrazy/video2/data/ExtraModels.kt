package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.data.dubbing.GeminiDubApi
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.data.dubbing.loadGeminiDubConfig
import kotlinx.coroutines.runBlocking

/**
 * Newer or extra Gemini-API models that may add free quota or quality. Nothing here is assumed to work on this user's
 * projects: a model joins the rotation only after a real request on one of the user's keys got an answer, the result is
 * saved on the phone and applied at start-up. Sources: Google's model/deprecation/pricing pages and third-party limit tables.
 */
internal object ExtraModels {
    /** Newest Google text models (Helium also takes audio). Tried FIRST once proven; the old chain stays as fallback. */
    val FRONT = listOf("gemini-helium", "gemini-4-hydrogen")
    /** Gemma 4 has a far larger free daily limit (third-party tables); the 2.5 models 404 for new accounts but may work here. Tried LAST. */
    val TAIL = listOf("gemini-3.8-flash-lite", "gemma-4-31b-it", "gemma-4-26b-a4b-it", "gemini-2.5-flash-lite", "gemini-2.5-flash")
    /** Speech-to-text, proven by Google's own model-metadata call (no quota spent). */
    val TRANSCRIBE = GeminiTranscriber.TRANSCRIBE_MODEL_1
    /** Older speech models: a separate voice quota, proven with one real speech request on the first key (weekly). */
    val TTS = listOf(GeminiDubModel.SPEAK_31, GeminiDubModel.SPEAK_25)

    private const val PREFS = "gemini-extra-models"
    private const val DAY_MS = 24 * 3_600_000L
    @Volatile private var verified: Set<String> = emptySet()

    fun isVerified(id: String) = id in verified

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = FRONT + TAIL + TRANSCRIBE + TTS.map { it.id }
        verified = all.filter { prefs.getBoolean(it, false) }.toSet()
        ModelChain.verifiedFront = FRONT.filter { it in verified }
        ModelChain.verifiedExtras = TAIL.filter { it in verified }
    }

    /** Runs [probe] by itself at most once a day (and once right after an update), so nobody has to find a button. */
    fun probeIfDue(context: Context, settings: AppSettings, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (now - prefs.getLong("lastProbe", 0L) < DAY_MS) return
        val keys = AppSettings.geminiSlots.mapNotNull { settings.getKey(it) }.distinct()
        if (keys.isEmpty()) return
        probe(context, keys, settings, speech = now - prefs.getLong("lastSpeechProbe", 0L) >= 7 * DAY_MS)
        prefs.edit().putLong("lastProbe", now).apply { if (prefs.contains("lastSpeechProbe").not() || now - prefs.getLong("lastSpeechProbe", 0L) >= 7 * DAY_MS) putLong("lastSpeechProbe", now) }.apply()
    }

    /** One tiny real request per candidate on each key until one answers; saves and applies the verified set. Report lines are Arabic. */
    fun probe(context: Context, keys: List<String>, settings: AppSettings? = null, speech: Boolean = true, chat: ChatClient = ChatClient()): List<String> {
        if (keys.isEmpty()) return emptyList()
        val lines = ArrayList<String>()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for (model in FRONT + TAIL) {
            var ok = false
            var note = ""
            for (key in keys) {
                val t0 = System.nanoTime()
                val r = chat.geminiAttempt(key, model, "Answer with one word.", "Say OK.")
                val ms = (System.nanoTime() - t0) / 1_000_000
                if (r is GeminiAttempt.Text) { ok = true; note = "$ms ms"; break }
                note = (r as? GeminiAttempt.Error)?.status?.let { "HTTP $it" } ?: "?"
            }
            prefs.putBoolean(model, ok)
            val role = if (model in FRONT) "هيتجرّب الأول قبل الباقي" else "احتياطي في الآخر"
            lines += if (ok) "✓ $model: اشتغل ($note) — $role" else "✗ $model: ما اشتغلش ($note)، مش هيتستخدم"
        }
        val transcribeOk = keys.any { GeminiProbe.check(it, TRANSCRIBE).first == GeminiProbe.Result.OK }
        prefs.putBoolean(TRANSCRIBE, transcribeOk)
        lines += if (transcribeOk) "✓ $TRANSCRIBE: موجود على مفتاحك، هيتستخدم للتفريغ قبل 3.5-transcribe (التفريغ الفعلي ما اتجرّبش من هنا)"
            else "✗ $TRANSCRIBE: جوجل مش لاقيه على مفاتيحك، التفريغ زي ما هو"
        if (speech && settings != null) {
            val api = GeminiDubApi(runBlocking { loadGeminiDubConfig(settings) })
            for (m in TTS) {
                val ok = runCatching { runBlocking { api.synthesizeOn(GeminiTake("Kore", "اختبار", "", "ar-EG"), null, 0, m) }.isNotEmpty() }.getOrDefault(false)
                prefs.putBoolean(m.id, ok)
                lines += if (ok) "✓ ${m.id}: صوت اشتغل — اتضاف كحصة صوت إضافية" else "✗ ${m.id}: ما اشتغلش، مش هيتستخدم"
            }
        }
        prefs.apply()
        load(context)
        return lines
    }
}
