package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.GeminiThinking
import com.ahcrazy.video2.core.net.ModelBench
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelProbe
import com.ahcrazy.video2.data.dubbing.GeminiDubApi
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.data.dubbing.loadGeminiDubConfig
import kotlinx.coroutines.runBlocking

/**
 * Newer or extra Gemini-API models that may add free quota or quality. Nothing here is assumed to work on this user's
 * projects: a model joins the rotation only after a real request on one of the user's keys got an answer, the result is
 * saved on the phone and applied at start-up. Sources: Google's model/deprecation/pricing pages and third-party limit tables.
 *
 * The request is a real one: the three-line Arabic translation of [ModelProbe] with the thinking level the translation uses, and the
 * answer must be Arabic and come within [SLOW_MS]. (The earlier check sent "Say OK.", which says nothing about a real translation.)
 * The same check runs on every model of the text chain; one that fails it sits on the bench ([ModelBench]) for a few hours.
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
    /** Raised when the way a model is judged changes: the first start after it checks everything again and trusts no old verdict. */
    private const val PROBE_VERSION = 2
    private const val PROBE_TIMEOUT_MS = 45_000L
    /** A three-line answer that takes longer than this cannot carry a 50-line batch. */
    internal const val SLOW_MS = 30_000L
    private const val BENCH_AFTER_CHECK_MS = 3 * 3_600_000L
    @Volatile private var verified: Set<String> = emptySet()

    /** What one real request told about one model: [ok] only when it answered in Arabic in time; [note] says what it was or why not. */
    data class Health(val ok: Boolean, val note: String, val limited: Boolean = false)

    internal fun verdict(r: GeminiAttempt, ms: Long): Health = when (r) {
        is GeminiAttempt.Text -> when {
            !ModelProbe.looksArabic(r.value) -> Health(false, "ردّ بلغة تانية")
            ms > SLOW_MS -> Health(false, "بطيء (${ms / 1000} ثانية)")
            else -> Health(true, String.format(java.util.Locale.ROOT, "%.1f ثانية", ms / 1000.0))
        }
        is GeminiAttempt.Error -> when {
            r.status == 429 -> Health(false, "الكوتة واقفة (HTTP 429)", limited = true)
            r.status == 0 -> Health(false, if (r.body.startsWith("no answer within")) "ما ردّش في ${PROBE_TIMEOUT_MS / 1000} ثانية" else "مفيش رد (${r.body.take(40)})")
            else -> Health(false, "HTTP ${r.status}")
        }
    }

    fun isVerified(id: String) = id in verified

    fun load(context: Context, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = FRONT + TAIL + TRANSCRIBE + TTS.map { it.id }
        verified = all.filter { prefs.getBoolean(it, false) }.toSet()
        // A verdict from the old "Say OK." check is not trusted for the text models until the real check ran once.
        val textTrusted = prefs.getInt("probeVersion", 0) >= PROBE_VERSION
        ModelChain.verifiedFront = if (textTrusted) FRONT.filter { it in verified } else emptyList()
        ModelChain.verifiedExtras = if (textTrusted) TAIL.filter { it in verified } else emptyList()
        // Models the daily check found unusable keep waiting at the end of the line until their rest is over.
        ModelChain.preferred("gemini").forEach { m ->
            val until = prefs.getLong("benchUntil:$m", 0L)
            if (until > now) ModelBench.shared.bench(m, until)
        }
    }

    /** Runs [probe] by itself at most once a day (and once right after an update), so nobody has to find a button. */
    fun probeIfDue(context: Context, settings: AppSettings, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (now - prefs.getLong("lastProbe", 0L) < DAY_MS && prefs.getInt("probeVersion", 0) >= PROBE_VERSION) return
        val keys = AppSettings.geminiSlots.mapNotNull { settings.getKey(it) }.distinct()
        if (keys.isEmpty()) return
        probe(context, keys, settings, speech = now - prefs.getLong("lastSpeechProbe", 0L) >= 7 * DAY_MS)
        prefs.edit().putLong("lastProbe", now).apply { if (prefs.contains("lastSpeechProbe").not() || now - prefs.getLong("lastSpeechProbe", 0L) >= 7 * DAY_MS) putLong("lastSpeechProbe", now) }.apply()
    }

    /**
     * One real three-line Arabic translation per Gemini text model (the front ones, the whole chain, the last-resort ones), on up to two
     * keys, each model starting on a different key so no project pays for all of them. Saves what it found and applies it. Report lines are Arabic.
     */
    fun probe(context: Context, keys: List<String>, settings: AppSettings? = null, speech: Boolean = true, chat: ChatClient = ChatClient()): List<String> {
        if (keys.isEmpty()) return emptyList()
        val lines = ArrayList<String>()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        val now = System.currentTimeMillis()
        val models = (FRONT + ModelChain.preferred("gemini") + TAIL).distinct()
        for ((i, model) in models.withIndex()) {
            var health = Health(false, "")
            for (attempt in 0 until minOf(2, keys.size)) {
                val key = keys[(i + attempt) % keys.size]
                val t0 = System.nanoTime()
                val r = chat.geminiAttempt(key, model, ModelProbe.SYSTEM, ModelProbe.USER, GeminiThinking.MEDIUM, PROBE_TIMEOUT_MS)
                val ms = (System.nanoTime() - t0) / 1_000_000
                health = verdict(r, ms)
                if (health.ok || health.limited) break
            }
            val inChain = model in ModelChain.preferred("gemini")
            if (model in FRONT || model in TAIL) prefs.putBoolean(model, health.ok)
            // A busy quota says nothing about the model; anything else that failed puts a chain model at the end of the line for a while.
            if (inChain) {
                if (!health.ok && !health.limited) prefs.putLong("benchUntil:$model", now + BENCH_AFTER_CHECK_MS)
                else prefs.remove("benchUntil:$model")
            }
            DiagLog.log("models", "gemini/$model: " + (if (health.ok) "real Arabic check passed, ${health.note}" else "real Arabic check failed, ${health.note}"))
            val role = when {
                model in FRONT -> "هيتجرّب الأول قبل الباقي"
                model in TAIL -> "احتياطي في الآخر"
                else -> "من الموديلات الأساسية"
            }
            lines += when {
                health.ok -> "✓ $model: ترجم بالعربي (${health.note}) — $role"
                health.limited -> "– $model: ${health.note}، هتتفحص تاني بعدين"
                inChain -> "✗ $model: ${health.note}، هيتأخّر لآخر الطابور كام ساعة"
                else -> "✗ $model: ${health.note}، مش هيتستخدم"
            }
        }
        prefs.putInt("probeVersion", PROBE_VERSION)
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
        load(context, now)
        return lines
    }
}
