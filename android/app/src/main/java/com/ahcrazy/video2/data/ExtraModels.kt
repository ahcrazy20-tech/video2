package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.GeminiThinking
import com.ahcrazy.video2.core.net.ModelBench
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelProbe
import com.ahcrazy.video2.data.dubbing.GeminiDubApi
import com.ahcrazy.video2.data.dubbing.GeminiDubConfig
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.data.dubbing.GeminiLiveEngine
import com.ahcrazy.video2.data.dubbing.LiveFailure
import com.ahcrazy.video2.data.dubbing.LiveProblem
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.core.dubbing.LiveReading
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
    /**
     * Tried LAST, each with a free quota of its own. Gemma 4 has a far larger daily limit (14,400 requests in third-party tables);
     * 2.5-flash-lite 404s for new accounts but may work here; the robotics model is a general Gemini 3 model that answers text.
     * Left out on purpose: gemini-2.5-flash (Google answers it with 3.5-flash-lite since 1 Dec 2026, so it adds nothing) and
     * gemini-3.8-flash-lite (only its speech version exists on Google's model and price pages).
     */
    val TAIL = listOf("gemma-4-31b-it", "gemma-4-26b-a4b-it", "gemini-2.5-flash-lite", "gemini-robotics-er-2-preview")

    /** Not worth a request: no free tier (carbon, neon, pro), or an old name Google answers with a model that is already in the chain. */
    private val SKIP = listOf("carbon", "neon", "argon", "pro", "gemini-3.7-flash", "gemini-3.5-flash", "gemini-2.5-flash")
    /** Names of models that do not take text and give text (sound, pictures, vectors, agents), and aliases of a model already known. */
    private val NOT_TEXT = listOf("image", "banana", "tts", "live", "audio", "transcribe", "translate", "embedding", "robotics", "computer", "omni",
        "decision", "research", "veo", "lyria", "genie", "imagen", "customtools", "latest", "exp")
    private const val MAX_NEW_PER_CHECK = 3

    /**
     * Text models on the user's own Google list ([listed], read daily by [ModelDiscovery]) that this version of the app has never heard
     * of: Google adds one every few weeks. They get the same real Arabic check and, when they pass, join as extra capacity.
     */
    internal fun unknownTextModels(listed: Collection<String>): List<String> {
        val known = (FRONT + ModelChain.preferred("gemini") + TAIL).toSet()
        return listed.asSequence().filter { it.startsWith("gemini-") || it.startsWith("gemma-") }
            .filter { it !in known && known.none { k -> Regex(Regex.escape(k) + "-\\d{3}").matches(it) } }
            .filterNot { id -> SKIP.any { s -> if (s.startsWith("gemini-")) id == s else s in id.split('-') } || NOT_TEXT.any { it in id } }
            .filterNot { id -> listOf("gemini-1", "gemini-2", "gemma-2", "gemma-3").any { id.startsWith("$it.") || id.startsWith("$it-") } }
            .distinct().sortedDescending().toList()
    }
    /** Speech-to-text, proven by Google's own model-metadata call (no quota spent). */
    val TRANSCRIBE = GeminiTranscriber.TRANSCRIBE_MODEL_1
    /** Older speech models: a separate voice quota, proven with one real speech request on the first key (weekly). */
    val TTS = listOf(GeminiDubModel.SPEAK_31, GeminiDubModel.SPEAK_25)

    private const val PREFS = "gemini-extra-models"
    private const val DAY_MS = 24 * 3_600_000L
    /** Raised when the way a model is judged changes: the first start after it checks everything again and trusts no old verdict. */
    private const val PROBE_VERSION = 5
    /**
     * Up to this check a lost connection was read as "this model does not work", and `gemini-3.8-live` was refused for an empty transcript
     * the app itself caused (its instruction belongs in the line's message, `LiveReading.instructionInTurn`): the weekly speech check
     * runs again at once.
     */
    private const val OFFLINE_AWARE_VERSION = 5
    /** A check the connection cut short is tried again this long after it, not a day later. */
    private const val RETRY_AFTER_CUT_MS = 3_600_000L
    /** Two models in a row that could not be reached at all: it is the phone's connection. */
    private const val LOST_IN_ROW = 2
    /** Verdicts of the text models from this check on are real translations (the ones before were the "Say OK." request). */
    private const val REAL_CHECK_VERSION = 2
    private const val PROBE_TIMEOUT_MS = 45_000L
    /** A three-line answer that takes longer than this cannot carry a 50-line batch. */
    internal const val SLOW_MS = 30_000L
    private const val BENCH_AFTER_CHECK_MS = 3 * 3_600_000L
    @Volatile private var verified: Set<String> = emptySet()

    /**
     * What one real request told about one model: [ok] only when it answered in Arabic in time; [note] says what it was or why not.
     * [limited] (a spent quota) and [offline] (the phone had no connection) say nothing about the model: what was known before stays.
     */
    data class Health(val ok: Boolean, val note: String, val limited: Boolean = false, val offline: Boolean = false) {
        val unknown: Boolean get() = limited || offline
    }

    internal fun verdict(r: GeminiAttempt, ms: Long): Health = when (r) {
        is GeminiAttempt.Text -> when {
            !ModelProbe.looksArabic(r.value) -> Health(false, "ردّ بلغة تانية")
            ms > SLOW_MS -> Health(false, "بطيء (${ms / 1000} ثانية)")
            else -> Health(true, String.format(java.util.Locale.ROOT, "%.1f ثانية", ms / 1000.0))
        }
        is GeminiAttempt.Error -> when {
            r.status == 429 -> Health(false, "الكوتة واقفة (HTTP 429)", limited = true)
            r.blocked -> Health(false, "رفض النص (${r.body.removePrefix(GeminiAttempt.BLOCKED_PREFIX).trim()})")
            r.status == 0 && r.body.startsWith("no answer within") -> Health(false, "ما ردّش في ${PROBE_TIMEOUT_MS / 1000} ثانية")
            r.status == 0 && r.body.startsWith("empty reply") -> Health(false, "رد فاضي")
            r.status == 0 -> Health(false, "الاتصال اتقطع", offline = true)
            else -> Health(false, "HTTP ${r.status}")
        }
    }

    fun isVerified(id: String) = id in verified

    /** One real line read aloud by a live model: [ok] only when the server's transcript of the voice is the line itself. */
    data class LiveCheck(val ok: Boolean, val note: String, val offline: Boolean = false)

    private fun checkLive(model: String, keys: List<String>): LiveCheck {
        val configs = keys.mapNotNull { GeminiDubConfig.from(it) }
        if (configs.isEmpty()) return LiveCheck(false, "المفتاح شكله مش مظبوط")
        val t0 = System.nanoTime()
        return try {
            runBlocking { GeminiLiveEngine(configs, listOf(model)).speak("Kore", LIVE_LINE, "") }
            LiveCheck(true, String.format(java.util.Locale.ROOT, "%.1f ثانية", (System.nanoTime() - t0) / 1e9))
        } catch (e: LiveFailure) {
            LiveCheck(false, when (e.problem) {
                LiveProblem.KEY -> "المفتاح اترفض (${e.message})"
                LiveProblem.QUOTA -> "الكوتة واقفة"
                LiveProblem.MODEL -> "جوجل رفضت الموديل (${e.message})"
                LiveProblem.NETWORK -> "الاتصال اتقطع (${e.message})"
                LiveProblem.TIMEOUT -> "ما ردّش في الوقت"
                LiveProblem.NOT_READ -> "ما قراش الجملة بالنص"
            }, offline = e.problem == LiveProblem.NETWORK)
        }
    }

    /** A question on purpose: a model that answers instead of reading fails here, not in a dub. */
    private const val LIVE_LINE = "إنت رايح فين دلوقتي؟ استناني خمس دقايق وهاجي معاك."

    fun load(context: Context, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val found = prefs.getStringSet("found", null).orEmpty().sortedDescending()
        val all = FRONT + TAIL + found + TRANSCRIBE + TTS.map { it.id } + LiveReading.MODELS
        verified = all.filter { prefs.getBoolean(it, false) }.toSet()
        // A verdict from the old "Say OK." check is not trusted for the text models until the real check ran once.
        val textTrusted = prefs.getInt("probeVersion", 0) >= REAL_CHECK_VERSION
        ModelChain.verifiedFront = if (textTrusted) FRONT.filter { it in verified } else emptyList()
        ModelChain.verifiedExtras = if (textTrusted) (found + TAIL).filter { it in verified } else emptyList()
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
        val speech = now - prefs.getLong("lastSpeechProbe", 0L) >= 7 * DAY_MS || prefs.getInt("probeVersion", 0) < OFFLINE_AWARE_VERSION
        val report = check(context, keys, settings, speech = speech)
        prefs.edit().putLong("lastProbe", if (report.complete) now else now - DAY_MS + RETRY_AFTER_CUT_MS)
            .apply { if (speech && report.complete) putLong("lastSpeechProbe", now) }.apply()
    }

    /** The Arabic [lines] of a check; not [complete] when the connection was lost before it ended (the rest keeps its old verdict). */
    internal class Report(val lines: List<String>, val complete: Boolean)

    /**
     * One real three-line Arabic translation per Gemini text model (the front ones, the whole chain, the last-resort ones), on up to two
     * keys, each model starting on a different key so no project pays for all of them. Saves what it found and applies it. Report lines are Arabic.
     */
    fun probe(context: Context, keys: List<String>, settings: AppSettings? = null, speech: Boolean = true, chat: ChatClient = ChatClient(),
              live: (model: String, keys: List<String>) -> LiveCheck = ::checkLive,
              transcribes: (key: String) -> Boolean? = ::checkTranscribe): List<String> =
        check(context, keys, settings, speech, chat, live, transcribes).lines

    /** Null = no connection, so nothing is known. */
    private fun checkTranscribe(key: String): Boolean? = GeminiProbe.check(key, TRANSCRIBE).let { (r, note) ->
        if (r == GeminiProbe.Result.OTHER && note == "network") null else r == GeminiProbe.Result.OK
    }

    internal fun check(context: Context, keys: List<String>, settings: AppSettings? = null, speech: Boolean = true, chat: ChatClient = ChatClient(),
                       live: (model: String, keys: List<String>) -> LiveCheck = ::checkLive,
                       transcribes: (key: String) -> Boolean? = ::checkTranscribe): Report {
        if (keys.isEmpty()) return Report(emptyList(), complete = true)
        val lines = ArrayList<String>()
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefs = stored.edit()
        val now = System.currentTimeMillis()
        // A model that was found on Google's list before stays checked daily; new names join a few at a time.
        val listed = ModelChain.live["gemini"].orEmpty()
        val before = stored.getStringSet("found", null).orEmpty().filter { listed.isEmpty() || it in listed }
        val fresh = unknownTextModels(listed).filter { it !in before && now - stored.getLong("newBad:$it", 0L) >= 7 * DAY_MS }
        if (fresh.isNotEmpty()) DiagLog.log("models", "gemini: ${fresh.size} text model(s) on the list are new to the app: ${fresh.joinToString(", ")}")
        val found = before + fresh.take(MAX_NEW_PER_CHECK)
        val keep = LinkedHashSet<String>()
        val models = (FRONT + ModelChain.preferred("gemini") + found + TAIL).distinct()
        var lost = 0
        for ((i, model) in models.withIndex()) {
            if (lost >= LOST_IN_ROW) { if (model in before) keep += model; continue }
            var health = Health(false, "")
            for (attempt in 0 until minOf(2, keys.size)) {
                val key = keys[(i + attempt) % keys.size]
                val t0 = System.nanoTime()
                val r = chat.geminiAttempt(key, model, ModelProbe.SYSTEM, ModelProbe.USER, GeminiThinking.MEDIUM, PROBE_TIMEOUT_MS)
                val ms = (System.nanoTime() - t0) / 1_000_000
                health = verdict(r, ms)
                if (health.ok || health.limited) break
            }
            lost = if (health.offline) lost + 1 else 0
            val inChain = model in ModelChain.preferred("gemini")
            // A spent quota keeps the verdict the model had, unless that one is from the old "Say OK." check.
            if (!inChain && (!health.unknown || stored.getInt("probeVersion", 0) < REAL_CHECK_VERSION)) prefs.putBoolean(model, health.ok)
            // A new name that failed is left alone for a week. "Limited" counts as failed for it: a quota nobody used yet is not spent, it is zero.
            if (model in found) {
                if (health.ok || (health.unknown && model in before)) keep += model else if (!health.offline) prefs.putLong("newBad:$model", now)
            }
            // A busy quota says nothing about the model; anything else that failed puts a chain model at the end of the line for a while.
            if (inChain) {
                if (!health.ok && !health.unknown) prefs.putLong("benchUntil:$model", now + BENCH_AFTER_CHECK_MS)
                else if (!health.offline) prefs.remove("benchUntil:$model")
            }
            DiagLog.log("models", "gemini/$model: " + (if (health.ok) "real Arabic check passed, ${health.note}"
                else if (health.unknown) "real Arabic check not possible now, ${health.note}" else "real Arabic check failed, ${health.note}"))
            val role = when {
                model in FRONT -> "هيتجرّب الأول قبل الباقي"
                model in TAIL -> "احتياطي في الآخر"
                model in found -> "موديل جديد من جوجل، احتياطي بعد الأساسيين"
                else -> "من الموديلات الأساسية"
            }
            lines += when {
                health.ok -> "✓ $model: ترجم بالعربي (${health.note}) — $role"
                health.unknown -> "– $model: ${health.note}، هتتفحص تاني بعدين"
                inChain -> "✗ $model: ${health.note}، هيتأخّر لآخر الطابور كام ساعة"
                else -> "✗ $model: ${health.note}، مش هيتستخدم"
            }
        }
        prefs.putInt("probeVersion", PROBE_VERSION)
        prefs.putStringSet("found", keep)
        fun cutShort(): Report {
            DiagLog.log("models", "the check stopped: no connection, the models that were not reached keep their old verdict")
            prefs.apply()
            load(context, now)
            return Report(lines + "– الاتصال اتقطع في نص الفحص: اللي ما اتفحصش فضل زي ما كان، وهيتفحص تاني لوحده", complete = false)
        }
        if (lost >= LOST_IN_ROW) return cutShort()
        for (m in LiveReading.MODELS) {
            val check = live(m, keys)
            // No connection says nothing about the model: what was known before stays.
            if (check.ok || !check.offline) prefs.putBoolean(m, check.ok)
            DiagLog.log("models", "gemini/$m: reading an Arabic line " + (if (check.ok) "passed, ${check.note}" else "failed, ${check.note}"))
            lines += if (check.ok) "✓ $m: قرا الجملة العربي بالنص (${check.note}) — صوت دبلجة احتياطي بعد ما كوتة الأصوات تخلص"
                else "✗ $m: ${check.note}، مش هيتستخدم في الدبلجة"
        }
        var transcribeOk = false
        var reached = false
        for (key in keys) {
            val there = transcribes(key) ?: continue
            reached = true
            if (there) { transcribeOk = true; break }
        }
        if (!reached) return cutShort()
        prefs.putBoolean(TRANSCRIBE, transcribeOk)
        lines += if (transcribeOk) "✓ $TRANSCRIBE: موجود على مفتاحك، هيتستخدم للتفريغ قبل 3.5-transcribe (التفريغ الفعلي ما اتجرّبش من هنا)"
            else "✗ $TRANSCRIBE: جوجل مش لاقيه على مفاتيحك، التفريغ زي ما هو"
        if (speech && settings != null) {
            val api = GeminiDubApi(runBlocking { loadGeminiDubConfig(settings) })
            for (m in TTS) {
                val spoken = runCatching { runBlocking { api.synthesizeOn(GeminiTake("Kore", "اختبار", "", "ar-EG"), null, 0, m) }.isNotEmpty() }
                val issue = (spoken.exceptionOrNull() as? DubFailure)?.issue
                if (issue == DubIssue.GEMINI_NETWORK) return cutShort()
                if (issue == DubIssue.GEMINI_LIMIT) { lines += "– ${m.id}: الكوتة واقفة، هيتفحص تاني بعدين"; continue }
                val ok = spoken.getOrDefault(false)
                prefs.putBoolean(m.id, ok)
                lines += if (ok) "✓ ${m.id}: صوت اشتغل — اتضاف كحصة صوت إضافية" else "✗ ${m.id}: ما اشتغلش، مش هيتستخدم"
            }
        }
        prefs.apply()
        load(context, now)
        return Report(lines, complete = true)
    }
}
