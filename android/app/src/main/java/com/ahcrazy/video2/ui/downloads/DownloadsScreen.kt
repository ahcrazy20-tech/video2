package com.ahcrazy.video2.ui.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material3.*
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import com.ahcrazy.video2.data.JobPlan
import com.ahcrazy.video2.data.WaitReason
import com.ahcrazy.video2.data.nextOccurrenceOfHour
import com.ahcrazy.video2.data.queueLinks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.media.DownloadCooldown
import com.ahcrazy.video2.core.media.YouTubeVideo
import com.ahcrazy.video2.core.media.httpMediaUrl
import com.ahcrazy.video2.core.model.DownloadJob
import com.ahcrazy.video2.core.model.DownloadState
import com.ahcrazy.video2.core.util.DownloadDiagnostics
import com.ahcrazy.video2.core.util.L10n
import com.ahcrazy.video2.data.PeerTubeDownloads
import com.ahcrazy.video2.data.ResolverType
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.components.cooldownSeconds
import com.ahcrazy.video2.ui.components.formatCooldown
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.GlowProgress
import com.ahcrazy.video2.ui.theme.appear
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadsScreen(ar: Boolean, onOpenSource: (DownloadJob) -> Unit, onOpenLibrary: () -> Unit) {
    val app = (LocalContext.current as android.app.Activity).app()
    val jobs by app.downloads.jobs.collectAsStateWithLifecycle()
    val rules by app.downloads.rules.rules.collectAsStateWithLifecycle()
    val waiting by app.downloads.rules.waiting.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var addOpen by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<String?>(null) }
    if (addOpen) AddLinksDialog(ar, onClose = { addOpen = false }) { text, plan ->
        addOpen = false
        adding = true
        scope.launch {
            val outcome = queueLinks(app, text, app.settings.downloadMaxHeight.first(), plan)
            adding = false
            report = buildString {
                append(if (ar) "اتضاف ${outcome.queued} للطابور" else "${outcome.queued} added to the queue")
                if (outcome.duplicates > 0) append(if (ar) " · ${outcome.duplicates} كانوا بيتحمّلوا بالفعل" else " · ${outcome.duplicates} already downloading")
                if (outcome.failed.isNotEmpty()) append(if (ar) " · ${outcome.failed.size} ما اتضافوش (افتحهم من المتصفح)" else " · ${outcome.failed.size} not added (open them in the browser)")
                if (outcome.serversOff) append(if (ar) "\nفعّل «خوادم التحميل الذكي» من الإعدادات لروابط YouTube." else "\nTurn on smart download servers in Settings for YouTube links.")
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(if (ar) "التحميلات" else "Downloads", style = MaterialTheme.typography.headlineMedium, color = V2.Text)
            Text(if (ar) "تابع التقدم وكمل التحميلات المتوقفة من هنا." else "Track progress and resume paused downloads here.",
                color = V2.TextDim)
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (ar) "قواعد التحميل" else "Download rules", style = MaterialTheme.typography.titleMedium)
                    RuleSwitch(if (ar) "على الواي فاي بس" else "Wi-Fi only", rules.wifiOnly) { app.downloads.rules.setWifiOnly(it) }
                    RuleSwitch(if (ar) "وقّف لو البطارية أقل من ٢٠٪ (إلا وهو بيشحن)" else "Wait below 20% battery (unless charging)",
                        rules.minBatteryPercent > 0) { app.downloads.rules.setMinBattery(if (it) 20 else 0) }
                    Text(if (ar) "القواعد بتمنع بداية تحميل جديد. اللي شغّال فعلًا بيكمل." else "Rules hold back new downloads. A running transfer keeps going.",
                        style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
                    Button(onClick = { addOpen = true }, enabled = !adding, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Text(if (adding) (if (ar) "بنضيف الروابط…" else "Adding links…") else (if (ar) "إضافة روابط كتير للطابور" else "Add many links to the queue"))
                    }
                    report?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = V2.Sky) }
                }
            }
        }
        if (jobs.isEmpty()) item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.CloudDownload, null, tint = V2.Mint)
                    Text(if (ar) "لسه مفيش تحميلات" else "No downloads yet", style = MaterialTheme.typography.titleMedium)
                    Text(if (ar) "اختار مصدر متاح من «الالتقاط» أو استخدم رابط تحميل مباشر." else "Choose a source in Capture, or use a direct download link.", color = V2.TextDim)
                }
            }
        } else item {
            val active = jobs.count { it.state.isBusy }
            val completed = jobs.count { it.state == DownloadState.COMPLETED }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = {}, enabled = false, label = { Text(if (ar) "$active قيد التحميل" else "$active in progress") },
                    colors = AssistChipDefaults.assistChipColors(disabledLabelColor = V2.Sky))
                AssistChip(onClick = onOpenLibrary, label = { Text(if (ar) "$completed في المكتبة" else "$completed in Library") })
            }
        }
        items(jobs, key = { it.id }) { job ->
            val page = httpMediaUrl(job.media.pageUrl ?: job.media.publicPageUrl ?: job.media.requestReferer)?.toString()
            val plan = app.downloads.rules.planOf(job.id)
            Box(Modifier.animateItem().appear(key = "download:${job.id}")) {
            JobRow(job, ar, cooldown = app.downloads.retryCooldown(job), waitReason = waiting[job.id], plan = plan,
                onFront = { app.downloads.rules.moveToFront(job.id, jobs) }, onBack = { app.downloads.rules.moveToBack(job.id, jobs) },
                onStartNow = { app.downloads.rules.clearPlan(job.id) },
                onPause = { app.downloads.cancel(job.id) }, onResume = { app.downloads.resume(job.id) },
                onRemove = { app.downloads.remove(job.id) }, onOpenSource = page?.let { { onOpenSource(job) } },
                onOpenLibrary = onOpenLibrary)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JobRow(job: DownloadJob, ar: Boolean, cooldown: DownloadCooldown?, waitReason: WaitReason?, plan: JobPlan,
                   onFront: () -> Unit, onBack: () -> Unit, onStartNow: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onRemove: () -> Unit,
                   onOpenSource: (() -> Unit)?, onOpenLibrary: () -> Unit) {
    val resolver = ResolverType.forMedia(job.media)
    val video = YouTubeVideo.fromMedia(job.media)
    val seconds = cooldownSeconds(cooldown?.untilMs)
    val peerTube = job.media.extractionMethod == PeerTubeDownloads.method
    val freshSource = (video != null || peerTube) && job.httpStatus !in setOf(401, 429) &&
        (peerTube || resolver != null || job.problem?.needsNewLink == true)
    val (icon, tint) = when (job.state) {
        DownloadState.COMPLETED -> Icons.Filled.CheckCircle to V2.Mint
        DownloadState.PAUSED -> Icons.Filled.PauseCircle to V2.Gold
        DownloadState.FAILED, DownloadState.BLOCKED_DRM -> Icons.Filled.ErrorOutline to V2.Danger
        else -> Icons.Filled.CloudDownload to V2.Sky
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(12.dp), color = tint.copy(alpha = .12f)) {
                    Icon(icon, null, Modifier.padding(9.dp).size(22.dp), tint = tint)
                }
                Column(Modifier.weight(1f)) {
                    Text(job.media.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(stateText(job, ar, waitReason, plan), style = MaterialTheme.typography.bodySmall, color = tint)
                    (resolver?.label ?: "PeerTube".takeIf { peerTube })?.let {
                        Text((if (ar) "المصدر: " else "Source: ") + it, style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
                    }
                }
                IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, if (ar) "إزالة من القائمة" else "Remove from queue", tint = V2.TextDim) }
            }
            if (job.state == DownloadState.RUNNING || job.state == DownloadState.PAUSED || job.state == DownloadState.COMPLETED) {
                val showPercent = job.progress > 0 || job.state == DownloadState.COMPLETED
                val bytes = L10n.fmtBytes(job.bytesWritten)
                Text(if (showPercent) "${(job.progress.coerceIn(0.0, 1.0) * 100).toInt()}% · $bytes" else bytes,
                    style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
                if (job.state == DownloadState.RUNNING && !showPercent) LinearProgressIndicator(Modifier.fillMaxWidth(), color = tint)
                else if (job.state != DownloadState.COMPLETED) GlowProgress(job.progress.toFloat().coerceIn(0f, 1f), Modifier.fillMaxWidth())
            }
            val error = if (job.httpStatus == 429) {
                if (ar) "المصدر وقف نقل الملف مؤقتًا (HTTP 429)." else "The source rate-limited the transfer (HTTP 429)."
            } else if (job.problem?.needsNewLink == true) {
                val status = job.httpStatus?.let { " (HTTP $it)" }.orEmpty()
                job.problem.text(ar) + status
            } else if (ar) job.errorMessage ?: job.problem?.ar else job.problem?.en?.let { en ->
                // The technical line is language-neutral; keep it for English users too.
                DownloadDiagnostics.detail(job.errorMessage)?.let { "$en\n$it" } ?: en
            } ?: when (job.state) {
                DownloadState.BLOCKED_DRM -> "This source is protected and can’t be downloaded."
                DownloadState.FAILED -> "The download didn’t finish. Check the source or try again."
                else -> null
            }
            error?.let { Text(it, color = V2.Gold, style = MaterialTheme.typography.bodySmall) }
            if (job.httpStatus == 429) job.rateLimitHost?.let {
                Text(it, color = V2.Sky, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
            }
            if (job.canRetry && seconds > 0) {
                val time = formatCooldown(seconds, ar)
                Text(if (ar) "ممكن تستأنف بعد $time." else "You can resume in $time.",
                    color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (job.state == DownloadState.QUEUED) {
                    TextButton(onClick = onFront) { Text(if (ar) "قدّمه" else "Move up") }
                    TextButton(onClick = onBack) { Text(if (ar) "اخّره" else "Move down") }
                    if (!plan.isDefault) TextButton(onClick = onStartNow) { Text(if (ar) "ابدأ دلوقتي" else "Start now") }
                }
                if (job.state.isBusy) TextButton(onClick = onPause) { Text(if (ar) "إيقاف مؤقت" else "Pause") }
                if (job.canRetry) TextButton(onClick = onResume, enabled = seconds == 0L) {
                    Text(if (job.state == DownloadState.FAILED) (if (ar) "حاول تاني" else "Try again") else (if (ar) "استئناف" else "Resume"))
                }
                if (onOpenSource != null && job.state == DownloadState.FAILED && job.httpStatus != 429) TextButton(onClick = onOpenSource) {
                    Text(when {
                        freshSource -> if (ar) "ابحث عن مصدر جديد" else "Find a fresh source"
                        job.problem?.needsNewLink == true -> if (ar) "ارجع للمصدر وافحص البدائل" else "Return to source and check alternatives"
                        else -> if (ar) "افتح صفحة المصدر" else "Open source page"
                    })
                }
                if (job.state == DownloadState.COMPLETED) TextButton(onClick = onOpenLibrary) { Text(if (ar) "افتح المكتبة" else "Open Library") }
            }
        }
    }
}

private fun stateText(job: DownloadJob, ar: Boolean, reason: WaitReason?, plan: JobPlan) = when (job.state) {
    DownloadState.QUEUED -> when (reason) {
        WaitReason.SCHEDULE -> {
            val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(plan.startAtMs))
            if (ar) "مجدول الساعة $at" else "Scheduled for $at"
        }
        WaitReason.CHARGING -> if (ar) "مستني الشاحن" else "Waiting for the charger"
        WaitReason.WIFI -> if (ar) "مستني الواي فاي" else "Waiting for Wi-Fi"
        WaitReason.BATTERY -> if (ar) "مستني البطارية تعلى" else "Waiting for the battery"
        null -> if (ar) "في الانتظار" else "Queued"
    }
    DownloadState.RUNNING -> if (ar) "جارٍ التحميل" else "Downloading"
    DownloadState.PAUSED -> if (ar) "متوقف مؤقتًا" else "Paused"
    DownloadState.FAILED -> if (job.problem?.needsNewLink == true) (if (ar) "محتاج رابط جديد" else "Needs a new link")
        else (if (ar) "التحميل ما اكتملش" else "Download incomplete")
    DownloadState.COMPLETED -> if (ar) "اتحفظ في المكتبة" else "Saved to Library"
    DownloadState.BLOCKED_DRM -> if (ar) "مصدر محمي بـ DRM" else "DRM protected"
}

@Composable
private fun RuleSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onChange)
    }
}

@Composable
private fun AddLinksDialog(ar: Boolean, onClose: () -> Unit, onAdd: (String, JobPlan) -> Unit) {
    var text by remember { mutableStateOf("") }
    var night by remember { mutableStateOf(false) }
    var hour by remember { mutableIntStateOf(2) }
    val clipboard = LocalClipboardManager.current
    AlertDialog(onDismissRequest = onClose,
        title = { Text(if (ar) "إضافة روابط للطابور" else "Add links to the queue") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, minLines = 4, maxLines = 8, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(if (ar) "الصق الروابط، كل رابط في سطر" else "Paste links, one per line") })
                TextButton(onClick = { clipboard.getText()?.text?.let { text = if (text.isBlank()) it else text + "\n" + it } }) {
                    Text(if (ar) "الصق من الحافظة" else "Paste from clipboard")
                }
                Row(Modifier.fillMaxWidth().clickable { night = !night }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(night, { night = it })
                    Text(if (ar) "ابدأ بالليل والتليفون بيشحن" else "Start at night, while charging")
                }
                if (night) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (ar) "الساعة: $hour:00" else "At: $hour:00", Modifier.weight(1f))
                    TextButton(onClick = { hour = (hour + 23) % 24 }) { Text("−") }
                    TextButton(onClick = { hour = (hour + 1) % 24 }) { Text("+") }
                }
                Text(if (ar) "روابط YouTube بتحتاج تفعيل «خوادم التحميل الذكي». أي صفحة تانية افتحها من المتصفح."
                    else "YouTube links need smart download servers turned on. Open other pages in the browser.",
                    style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = {
                onAdd(text, if (night) JobPlan(nextOccurrenceOfHour(hour, System.currentTimeMillis()), needsCharging = true) else JobPlan())
            }) { Text(if (ar) "أضف" else "Add") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(if (ar) "إلغاء" else "Cancel") } })
}
