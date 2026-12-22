package com.ahcrazy.video2.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.ahcrazy.video2.data.follow.ShowFollow
import com.ahcrazy.video2.data.live.LiveCaptionService
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Live captions over other apps, and following shows for new episodes. */
@Composable
internal fun LiveTools(ar: Boolean, hasGroqKey: Boolean) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var liveNote by remember { mutableStateOf<String?>(null) }
    val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            LiveCaptionService.start(app, result.resultCode, data)
            liveNote = if (ar) "شغالة. افتح أي تطبيق فيه فيديو. ضغطة طويلة على الترجمة توقفها." else "Running. Open any video app. Long-press the caption to stop."
        }
    }
    fun askCapture() {
        projection.launch(app.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] != false) askCapture()
        else liveNote = if (ar) "محتاجين إذن الصوت عشان نسمع الفيديو." else "The audio permission is needed."
    }
    fun startLive() {
        if (Build.VERSION.SDK_INT < 29) { liveNote = if (ar) "محتاجة أندرويد 10 أو أحدث." else "Needs Android 10 or newer."; return }
        if (!hasGroqKey) { liveNote = if (ar) "ضيف مفتاح Groq الأول (مفاتيح الـAPI)." else "Add a Groq key first."; return }
        if (!Settings.canDrawOverlays(app)) {
            liveNote = if (ar) "فعّل «الظهور فوق التطبيقات» لكادر، وبعدين دوس «ابدأ» تاني." else "Allow drawing over other apps, then press Start again."
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}")))
            return
        }
        val needed = listOfNotNull(Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 })
            .filter { ContextCompat.checkSelfPermission(app, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) askCapture() else permissions.launch(needed.toTypedArray())
    }

    var url by remember { mutableStateOf("") }
    var follows by remember { mutableStateOf(ShowFollow.list(app)) }
    var followNote by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (ar) "ترجمة حية فوق أي تطبيق (تجريبية)" else "Live captions over any app (experimental)", fontSize = 14.sp)
                Text(if (ar) "بيسمع صوت الفيديو من أي تطبيق ويعرض ترجمته بالعربي بتأخير كام ثانية (Groq). تطبيقات كتير زي خدمات البث بتمنع التقاط صوتها."
                    else "Hears the video in another app and shows Arabic captions a few seconds late (Groq). Many streaming apps block sound capture.",
                    fontSize = 11.sp, color = V2.TextDim)
                Button(onClick = ::startLive, modifier = Modifier.fillMaxWidth()) { Text(if (ar) "ابدأ" else "Start") }
                TextButton(onClick = { LiveCaptionService.stop(app); liveNote = null }) { Text(if (ar) "وقّف" else "Stop") }
                liveNote?.let { Text(it, fontSize = 12.sp, color = V2.Mint) }
            }
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (ar) "متابعة المسلسلات (تنبيه بالحلقة الجديدة)" else "Follow shows (new episode alerts)", fontSize = 14.sp)
                Text(if (ar) "الصق رابط صفحة المسلسل أو قائمة/قناة يوتيوب. مرتين في اليوم هنشوف الجديد ونبعتلك إشعار، وبالضغط عليه يتفتح الرابط. مش بينزّل لوحده."
                    else "Paste a show page or a YouTube playlist/channel. Checked about twice a day; tapping the alert opens the link. It doesn't download by itself.",
                    fontSize = 11.sp, color = V2.TextDim)
                OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("https://…", fontSize = 12.sp) }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(enabled = !busy && url.trim().startsWith("http"), modifier = Modifier.fillMaxWidth(), onClick = {
                    busy = true
                    followNote = if (ar) "بقرا الصفحة…" else "Reading the page…"
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { ShowFollow.add(app, url.trim()) } }
                        followNote = result.fold({ if (ar) "بتتابعه دلوقتي ($it رابط موجود حالياً)." else "Following ($it links there now)." },
                            { if (ar) "ملقيتش حلقات في الرابط ده، أو الموقع مانع القراءة." else "No episodes found there, or the site blocks reading." })
                        if (result.isSuccess) url = ""
                        follows = ShowFollow.list(app)
                        busy = false
                    }
                }) { Text(if (ar) "تابع" else "Follow") }
                follows.forEach { show ->
                    Text(show.url, fontSize = 11.sp, color = V2.TextDim, maxLines = 1)
                    TextButton(onClick = { ShowFollow.remove(app, show.url); follows = ShowFollow.list(app) }) { Text(if (ar) "إلغاء المتابعة" else "Unfollow") }
                }
                if (follows.isNotEmpty()) OutlinedButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val n = withContext(Dispatchers.IO) { ShowFollow.check(app) }
                        followNote = if (ar) "الجديد: $n" else "New: $n"
                        busy = false
                    }
                }) { Text(if (ar) "افحص دلوقتي" else "Check now") }
                followNote?.let { Text(it, fontSize = 12.sp, color = V2.Mint) }
            }
        }
    }
}
