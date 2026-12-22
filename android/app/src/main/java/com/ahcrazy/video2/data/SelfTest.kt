package com.ahcrazy.video2.data

import android.app.AlarmManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.data.dubbing.AndroidDubEngine
import com.ahcrazy.video2.data.dubbing.HeadlessOptions
import com.ahcrazy.video2.data.dubbing.NightDub
import com.ahcrazy.video2.data.dubbing.SupertonicModel
import com.ahcrazy.video2.data.dubbing.loadGeminiDubKeys
import com.ahcrazy.video2.data.dubbing.loadGroqDubConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class CheckStatus { OK, WARN, FAIL }

/** One line of the self-test report: what was checked, the outcome, and what to do about it. */
data class CheckResult(val id: String, val labelAr: String, val labelEn: String, val status: CheckStatus, val detailAr: String, val detailEn: String)

/**
 * "Does it work on my phone?": checks the things that cannot be tested in the cloud (keys, permissions, voices, background
 * work) and does one tiny real text request. Nothing here changes any setting or spends voice quota.
 */
object SelfTest {
    suspend fun run(context: Context, onResult: (CheckResult) -> Unit) = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        val app = ctx as Video2Application
        fun emit(id: String, ar: String, en: String, s: CheckStatus, dAr: String, dEn: String) = onResult(CheckResult(id, ar, en, s, dAr, dEn))

        val keyCount = runCatching { loadGeminiDubKeys(app.settings).configs.size }.getOrDefault(0)
        emit("keys", "مفاتيح Gemini", "Gemini keys", if (keyCount > 0) CheckStatus.OK else CheckStatus.FAIL,
            if (keyCount > 0) "$keyCount مفتاح محفوظ" else "مفيش مفاتيح. ضيفها من الإعدادات.",
            if (keyCount > 0) "$keyCount keys saved" else "No keys. Add them in Settings.")

        val chat = withTimeoutOrNull(40_000L) { runCatching { app.translations.askAnyChat("Reply with the single word OK.", "Say OK.") }.getOrNull() }
        emit("chat", "طلب نصي حقيقي", "Real text request", if (!chat.isNullOrBlank()) CheckStatus.OK else CheckStatus.FAIL,
            if (!chat.isNullOrBlank()) "رد النموذج، يعني المفاتيح والنت شغالين." else "ما فيش رد. المفاتيح خلصت كوتا أو النت واقع.",
            if (!chat.isNullOrBlank()) "A model answered: keys and network work." else "No answer: quota spent or no network.")

        val groq = runCatching { loadGroqDubConfig(app.settings) != null }.getOrDefault(false)
        emit("groq", "Groq (صوت احتياطي وكابشن مباشر)", "Groq (backup voice, live captions)", if (groq) CheckStatus.OK else CheckStatus.WARN,
            if (groq) "مفتاح موجود" else "مفيش مفتاح Groq.", if (groq) "Key present" else "No Groq key.")

        val offline = SupertonicModel.isReady(ctx)
        emit("offline", "الأصوات أوفلاين", "Offline voices", if (offline) CheckStatus.OK else CheckStatus.WARN,
            if (offline) "الموديل منزّل." else "الموديل مش منزّل (اختياري، من الإعدادات).", if (offline) "Model downloaded." else "Model not downloaded (optional, in Settings).")

        val voices = runCatching { AndroidDubEngine.use(ctx) { it.catalog() }.voices.size }.getOrDefault(0)
        emit("tts", "أصوات التليفون", "Phone voices", if (voices > 0) CheckStatus.OK else CheckStatus.WARN,
            "$voices صوت", "$voices voices")

        val consent = HeadlessOptions.load(ctx) != null
        emit("consent", "دبلجة بالليل والتطبيق مقفول", "Night dub with the app closed", if (consent) CheckStatus.OK else CheckStatus.WARN,
            if (consent) "جاهزة. الطابور فيه ${NightDub.queue(ctx).size} فيديو." else "ابدأ دبلجة Gemini مرة واحدة الأول.",
            if (consent) "Ready. ${NightDub.queue(ctx).size} videos queued." else "Start one Gemini dub first.")

        val notifications = NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        emit("notif", "الإشعارات", "Notifications", if (notifications) CheckStatus.OK else CheckStatus.FAIL,
            if (notifications) "مفعّلة" else "مقفولة: مش هتعرف إن الدبلجة خلصت أو وقفت.",
            if (notifications) "On" else "Off: you will not hear when a dub finishes or stops.")

        val overlay = Settings.canDrawOverlays(ctx)
        emit("overlay", "الكابشن العايم فوق التطبيقات", "Floating captions over apps", if (overlay) CheckStatus.OK else CheckStatus.WARN,
            if (overlay) "الإذن موجود" else "الإذن مش مفعّل (مطلوب للكابشن المباشر بس).", if (overlay) "Permission granted" else "Permission off (needed for live captions only).")

        val power = ctx.getSystemService(PowerManager::class.java)
        val unrestricted = power?.isIgnoringBatteryOptimizations(ctx.packageName) == true
        emit("battery", "توفير البطارية", "Battery optimisation", if (unrestricted) CheckStatus.OK else CheckStatus.WARN,
            if (unrestricted) "التطبيق مستثنى" else "ممكن أندرويد يوقف الدبلجة الطويلة. استثنِ التطبيق من توفير البطارية.",
            if (unrestricted) "App is exempt" else "Android may stop long dubs. Exempt the app from battery optimisation.")

        val alarms = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true else true
        emit("alarm", "منبّه الحراسة", "Watchdog alarm", if (alarms) CheckStatus.OK else CheckStatus.WARN,
            if (alarms) "شغّال" else "المنبّه الدقيق مقفول: التنبيه ممكن يتأخر.", if (alarms) "Works" else "Exact alarms are off: the alert may be late.")

        val free = ctx.filesDir.usableSpace / (1024 * 1024 * 1024)
        emit("space", "المساحة الفاضية", "Free space", if (free >= 2) CheckStatus.OK else CheckStatus.WARN,
            "$free جيجا", "$free GB")
    }

    fun report(results: List<CheckResult>, ar: Boolean): String = results.joinToString("\n") { r ->
        val mark = when (r.status) { CheckStatus.OK -> "OK  "; CheckStatus.WARN -> "WARN"; CheckStatus.FAIL -> "FAIL" }
        "$mark ${if (ar) r.labelAr else r.labelEn}: ${if (ar) r.detailAr else r.detailEn}"
    }
}
