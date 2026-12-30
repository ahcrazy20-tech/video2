package com.ahcrazy.video2.ui.dubbing

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.dubbing.DubResume
import com.ahcrazy.video2.data.dubbing.DubRow
import com.ahcrazy.video2.data.dubbing.DubStatus
import com.ahcrazy.video2.data.dubbing.buildDubRow
import com.ahcrazy.video2.data.dubbing.dubCheckpointExists
import com.ahcrazy.video2.data.dubbing.loadGeminiDubKeys
import com.ahcrazy.video2.data.dubbing.loadGroqDubConfig
import com.ahcrazy.video2.data.dubbing.orderDubRows
import com.ahcrazy.video2.data.dubbing.quotaResetFor
import com.ahcrazy.video2.ui.components.EmptyState
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.components.cooldownSeconds
import com.ahcrazy.video2.ui.components.formatCooldown
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.GlowProgress
import com.ahcrazy.video2.ui.theme.EqualizerBars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import com.ahcrazy.video2.data.dubbing.DubExport
import com.ahcrazy.video2.data.dubbing.DubExportKind
import com.ahcrazy.video2.data.dubbing.exportStem
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal data class DubBoard(val rows: List<DubRow>, val keyCount: Int, val parkedKeys: Int, val groqReady: Boolean)

/**
 * The dubbing control screen: how much of each video is dubbed, what it's waiting for, and the buttons to carry on.
 * It only reads what the dubbing sheet already saved (finished voice lines, speaker analysis, last state); it never calls a service.
 */
@Composable
internal fun DubbingControlScreen(ar: Boolean, sheetOpen: Boolean, onBack: () -> Unit,
                                  onContinue: (SavedVideo, Boolean) -> Unit, onPlay: (SavedVideo) -> Unit,
                                  onRunAll: (List<SavedVideo>) -> Unit = {}) {
    val ctx = LocalContext.current
    val app = (ctx as android.app.Activity).app()
    val videos by app.library.videos.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var restart by remember { mutableStateOf<SavedVideo?>(null) }
    var removeAudio by remember { mutableStateOf<SavedVideo?>(null) }
    var exporting by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun export(video: SavedVideo, kind: DubExportKind) {
        if (exporting?.first == video.id && exporting?.second?.startsWith("…") == true) return
        scope.launch {
            exporting = video.id to "…"
            try {
                when (kind) {
                    DubExportKind.AUDIO -> {
                        val f = DubExport.audio(ctx, video)
                        DubExport.share(ctx, f, "audio/wav", video.title)
                        exporting = video.id to (if (ar) "صوت الدبلجة جاهز للمشاركة" else "Dub audio is ready to share")
                    }
                    DubExportKind.VIDEO -> {
                        val f = DubExport.video(ctx, video, app.musicSeparator.musicFile(video.id).takeIf { app.musicSeparator.isReady(video.id) }) { exporting = video.id to "… $it%" }
                        DubExport.share(ctx, f, "video/mp4", video.title)
                        exporting = video.id to (if (ar) "الفيديو المدبلج جاهز للمشاركة" else "Dubbed video is ready to share")
                    }
                    DubExportKind.SRT -> {
                        val src = (video.subtitleFiles["bilingual"] ?: video.subtitleFiles["target"])?.let(::File)?.takeIf { it.isFile }
                            ?: throw IllegalStateException(if (ar) "مفيش ترجمة محفوظة" else "No saved subtitles")
                        val f = withContext(Dispatchers.IO) {
                            File(File(ctx.cacheDir, "export-dub").apply { mkdirs() }, exportStem(video.title, "subtitles") + "-bilingual.srt")
                                .also { src.copyTo(it, overwrite = true) }
                        }
                        DubExport.share(ctx, f, "application/x-subrip", video.title)
                        exporting = video.id to (if (ar) "ملف الترجمة جاهز للمشاركة" else "Subtitle file is ready to share")
                    }
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
            catch (e: Exception) { exporting = video.id to ((if (ar) "فشل التصدير: " else "Export failed: ") + (e.message ?: e.javaClass.simpleName)) }
        }
    }
    val board by produceState<DubBoard?>(null, videos, refresh, sheetOpen) {
        // Re-read after the sheet closes: it may have saved more lines.
        if (!sheetOpen) value = withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val keys = runCatching { loadGeminiDubKeys(app.settings) }.getOrNull()
            val slots = keys?.slots?.zip(keys.configs) { slot, config -> "$slot-${config.fingerprint}" }.orEmpty()
            val health = ctx.getSharedPreferences("gemini-key-health", Context.MODE_PRIVATE).all
                .mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
            val reset = quotaResetFor(health, slots, now)
            val rows = videos.filter { it.hasSubtitles || it.hasDubbedAudio }.map { video ->
                val resume = DubResume.forVideo(ctx, video.id)
                buildDubRow(video, resume.readProgress(), dubCheckpointExists(resume.folder), reset, now)
            }
            DubBoard(orderDubRows(rows), slots.size, slots.count { (health["$it:SPEECH"] ?: 0L) > now },
                runCatching { loadGroqDubConfig(app.settings) != null }.getOrDefault(false))
        }
    }

    Column(Modifier.fillMaxSize().background(V2.Bg).padding(14.dp).testTag("dubcontrol.screen")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, modifier = Modifier.testTag("dubcontrol.back")) { Text("← " + if (ar) "رجوع" else "Back") }
            Text(if (ar) "شاشة تحكم الدبلجة" else "Dubbing control", fontWeight = FontWeight.Bold, fontSize = 18.sp,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { refresh++ }, modifier = Modifier.testTag("dubcontrol.refresh")) { Text(if (ar) "تحديث" else "Refresh") }
        }
        val current = board
        when {
            current == null -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) { CircularProgressIndicator() }
            current.rows.isEmpty() -> EmptyState(Icons.Outlined.Waves,
                if (ar) "مفيش فيديوهات جاهزة للدبلجة" else "No videos ready to dub",
                if (ar) "الفيديو لازم يكون له ترجمة محفوظة الأول. بعد ما تترجمه هيظهر هنا."
                else "A video needs saved subtitles first. Once translated it will appear here.")
            else -> {
                Text(if (ar) "كل فيديو بيظهر هنا بنسبة الدبلجة بتاعته. «كمّل» بيفتح الدبلجة وبيكمّل من آخر سطر اتحفظ من غير ما يصرف طلبات على السطور اللي خلصت."
                    else "Each video shows how much of it is dubbed. “Continue” opens dubbing and resumes after the last saved line without spending requests on finished lines.",
                    fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.padding(bottom = 8.dp))
                if (current.keyCount > 0 || current.groqReady) GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Text(keysLine(ar, current), fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.testTag("dubcontrol.keys"))
                }
                val toRun = current.rows.filter { it.status != DubStatus.COMPLETE && it.canContinue }.map { it.video }
                if (toRun.size >= 2 && current.keyCount > 0) OutlinedButton(onClick = { onRunAll(toRun) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("dubcontrol.runall")) {
                    Text(if (ar) "دبلج الكل بالترتيب (${toRun.size} فيديو، واحد ورا التاني)" else "Dub all in order (${toRun.size} videos, one after another)")
                }
                if (toRun.size >= 2 && current.keyCount > 0) {
                    val night by com.ahcrazy.video2.data.dubbing.DubAutoResume.overnight.collectAsState()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp).testTag("dubcontrol.overnight")) {
                        androidx.compose.material3.Checkbox(checked = night, onCheckedChange = { com.ahcrazy.video2.data.dubbing.DubAutoResume.overnight.value = it })
                        Text(if (ar) "وضع الليل: ما يبدأش كل فيديو غير والموبايل على الشاحن وواي فاي (سيب التطبيق مفتوح)"
                            else "Overnight: start each video only while charging on Wi-Fi (keep the app open)", fontSize = 12.sp, color = V2.TextDim)
                    }
                }
                if (toRun.isNotEmpty() && current.keyCount > 0) {
                    var queued by remember { mutableStateOf(com.ahcrazy.video2.data.dubbing.NightDub.queue(ctx).size) }
                    val ready = com.ahcrazy.video2.data.dubbing.NightDub.ready(ctx)
                    OutlinedButton(onClick = {
                        com.ahcrazy.video2.data.dubbing.NightDub.enqueue(ctx, toRun.map { it.id })
                        queued = com.ahcrazy.video2.data.dubbing.NightDub.queue(ctx).size
                    }, enabled = ready, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("dubcontrol.night")) {
                        Text(if (ar) "دبلج بالليل والتطبيق مقفول (${toRun.size} فيديو)" else "Dub at night with the app closed (${toRun.size} videos)")
                    }
                    Text(when {
                        !ready -> if (ar) "ابدأ دبلجة Gemini مرة واحدة الأول عشان التطبيق يفتكر إعداداتك وموافقتك."
                            else "Start one Gemini dub first so the app remembers your settings and consent."
                        queued > 0 -> if (ar) "في الطابور $queued فيديو. بيشتغل لوحده والموبايل على الشاحن وواي فاي، حتى لو التطبيق مقفول."
                            else "$queued videos queued. They run by themselves while charging on Wi-Fi, even with the app closed."
                        else -> if (ar) "بيشتغل والموبايل على الشاحن وواي فاي، حتى لو التطبيق مقفول."
                            else "Runs while charging on Wi-Fi, even with the app closed."
                    }, fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.padding(bottom = 10.dp))
                }
                val voiceState by com.ahcrazy.video2.data.dubbing.SupertonicDownload.state.collectAsState()
                val speakerState by com.ahcrazy.video2.data.dubbing.SpeakerModel.state.collectAsState()
                val offlineReady = remember(current, voiceState) { com.ahcrazy.video2.data.dubbing.SupertonicModel.isReady(ctx) }
                val speakersReady = remember(current, speakerState) { com.ahcrazy.video2.data.dubbing.SpeakerModel.isReady(ctx) }
                LocalDubStatus(ar, offlineReady, speakersReady, voiceState.running, speakerState.running,
                    voiceState.done, speakerState.done)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(current.rows, key = { it.video.id }) { row ->
                        DubCard(row, ar, onContinue = { com.ahcrazy.video2.data.dubbing.OfflineNow.videoId = null; onContinue(row.video, row.hasCheckpoint || row.provider == DubProvider.GEMINI.id) },
                            onPlay = { onPlay(row.video) }, onRestart = { restart = row.video }, onRemoveAudio = { removeAudio = row.video },
                            onExport = { export(row.video, it) }, exportNote = exporting?.takeIf { it.first == row.video.id }?.second,
                            onContinueOffline = if (offlineReady) ({
                                com.ahcrazy.video2.data.dubbing.OfflineNow.videoId = row.video.id
                                onContinue(row.video, true)
                            }) else null)
                    }
                }
            }
        }
    }
    restart?.let { video ->
        AlertDialog(onDismissRequest = { restart = null },
            title = { Text(if (ar) "نبدأ الدبلجة من الأول؟" else "Restart dubbing from scratch?") },
            text = { Text(if (ar) "هيتمسح التقدم المحفوظ (السطور اللي اتولّدت وتحليل المتحدثين)، وأي كمّل بعد كده هيصرف طلبات جديدة. الدبلجة اللي محفوظة في المكتبة بتفضل لحد ما تحفظ واحدة جديدة."
                else "Saved progress (generated lines and speaker analysis) will be erased, and continuing spends new requests. The dub already in your library stays until you save a new one.") },
            confirmButton = { TextButton(onClick = {
                restart = null
                scope.launch { withContext(Dispatchers.IO) { DubResume.forVideo(ctx, video.id).clear() }; refresh++ }
            }, modifier = Modifier.testTag("dubcontrol.restart.confirm")) { Text(if (ar) "ابدأ من الأول" else "Restart", color = V2.Danger) } },
            dismissButton = { TextButton(onClick = { restart = null }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
    removeAudio?.let { video ->
        AlertDialog(onDismissRequest = { removeAudio = null },
            title = { Text(if (ar) "نمسح صوت الدبلجة؟" else "Delete the dubbed audio?") },
            text = { Text(if (ar) "هيتمسح صوت الدبلجة المحفوظ للفيديو ده بس. الفيديو والترجمة والتقدم المحفوظ مش هيتأثروا، وتقدر تعمل الدبلجة تاني من غير طلبات جديدة للسطور اللي خلصت."
                else "Only this video's saved dubbed audio is removed. The video, subtitles and saved progress stay, and you can rebuild it without new requests for finished lines.") },
            confirmButton = { TextButton(onClick = {
                removeAudio = null
                scope.launch { withContext(Dispatchers.IO) { app.library.removeDub(video.id) }; refresh++ }
            }, modifier = Modifier.testTag("dubcontrol.remove.confirm")) { Text(if (ar) "امسح" else "Delete", color = V2.Danger) } },
            dismissButton = { TextButton(onClick = { removeAudio = null }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
}

private fun keysLine(ar: Boolean, board: DubBoard): String {
    val waiting = board.parkedKeys
    return if (ar) {
        "مفاتيح Gemini: ${board.keyCount}" + (if (waiting > 0) " ($waiting منها واقف لحد تجديد الحصة)" else "") +
            " · " + if (board.groqReady) "Groq جاهز كاحتياطي" else "مفيش مفتاح Groq"
    } else {
        "Gemini keys: ${board.keyCount}" + (if (waiting > 0) " ($waiting waiting for quota reset)" else "") +
            " · " + if (board.groqReady) "Groq ready as fallback" else "No Groq key"
    }
}

internal fun formatDubTime(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val h = total / 3600; val m = total / 60 % 60; val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

internal fun DubStatus.label(ar: Boolean) = when (this) {
    DubStatus.NOT_STARTED -> if (ar) "لسه ما بدأتش" else "Not started"
    DubStatus.RUNNING -> if (ar) "شغّالة دلوقتي" else "In progress"
    DubStatus.WAITING -> if (ar) "مستنية الحصة" else "Waiting for quota"
    DubStatus.PAUSED -> if (ar) "واقفة في النص" else "Paused"
    DubStatus.FAILED -> if (ar) "وقفت بسبب خطأ" else "Failed"
    DubStatus.PARTIAL -> if (ar) "مدبلجة مع سطور متخطّية" else "Dubbed, some cues skipped"
    DubStatus.COMPLETE -> if (ar) "مكتملة" else "Complete"
}

private fun DubStatus.color(): Color = when (this) {
    DubStatus.COMPLETE -> V2.Mint
    DubStatus.FAILED -> V2.Danger
    DubStatus.WAITING, DubStatus.PAUSED, DubStatus.PARTIAL -> V2.Gold
    DubStatus.RUNNING -> V2.Mint
    DubStatus.NOT_STARTED -> V2.TextDim
}

@Composable
internal fun DubCard(row: DubRow, ar: Boolean, onContinue: () -> Unit, onPlay: () -> Unit, onRestart: () -> Unit, onRemoveAudio: () -> Unit,
                     onExport: (DubExportKind) -> Unit = {}, exportNote: String? = null, onContinueOffline: (() -> Unit)? = null) {
    val id = row.video.id
    GlassCard(Modifier.fillMaxWidth().testTag("dubcontrol.card.$id")) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(row.video.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (row.status == DubStatus.RUNNING) EqualizerBars(active = true, color = V2.Mint)
                Text(row.status.label(ar) + if (row.percent > 0 || row.totalLines > 0) " · ${row.percent}%" else "",
                    fontSize = 12.sp, color = row.status.color(), modifier = Modifier.testTag("dubcontrol.status.$id"))
            }
            if (row.status != DubStatus.NOT_STARTED) GlowProgress(row.fraction,
                modifier = Modifier.fillMaxWidth().testTag("dubcontrol.progress.$id"))
            if (row.totalLines > 0) Text(if (ar) "${row.doneLines} من ${row.totalLines} سطر اتدبلج · ${formatDubTime(row.doneSec)} من ${formatDubTime(row.totalSec)}"
                else "${row.doneLines} of ${row.totalLines} lines dubbed · ${formatDubTime(row.doneSec)} of ${formatDubTime(row.totalSec)}",
                fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.testTag("dubcontrol.counts.$id"))
            else if (row.video.hasDubbedAudio) Text(if (ar) "الدبلجة محفوظة (${formatDubTime(row.totalSec)})" else "Dub saved (${formatDubTime(row.totalSec)})",
                fontSize = 12.sp, color = V2.TextDim)
            if (row.waitUntilMs > 0) {
                val left = cooldownSeconds(row.waitUntilMs)
                if (left > 0) Text(if (ar) "هتكمّل بعد ${formatCooldown(left, true)}" else "Can continue in ${formatCooldown(left, false)}",
                    fontSize = 12.sp, color = V2.Gold, modifier = Modifier.testTag("dubcontrol.wait.$id"))
            }
            if (row.skipped > 0) Text(if (ar) "${row.skipped} سطر اتخطّى (ضيق توقيت أو الصوت ما اتولّدش) — «كمّل» بيعيد محاولتهم" else "${row.skipped} cues skipped (too tight or not spoken); continue retries them",
                fontSize = 12.sp, color = V2.Gold)
            val remaining = row.totalLines - row.doneLines
            if (row.status == DubStatus.PAUSED || row.status == DubStatus.FAILED || row.status == DubStatus.WAITING) {
                if (remaining > 0) Text(if (ar) "باقي $remaining سطر" else "$remaining lines left", fontSize = 12.sp, color = V2.TextDim)
            }
            row.issue?.let { Text(DubFailure(it).dubMessage(ar), fontSize = 12.sp, color = V2.Danger, maxLines = 4, overflow = TextOverflow.Ellipsis) }
            if (row.video.hasDubbedAudio) Text(if (ar) "المزوّد: ${providerName(row.provider)}" else "Provider: ${providerName(row.provider)}",
                fontSize = 11.sp, color = V2.TextDim)
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (row.status != DubStatus.COMPLETE) Button(onClick = onContinue, enabled = row.canContinue,
                    modifier = Modifier.weight(1f).testTag("dubcontrol.continue.$id")) {
                    Text(when (row.status) {
                        DubStatus.NOT_STARTED -> if (ar) "ابدأ الدبلجة" else "Start dubbing"
                        DubStatus.PARTIAL -> if (ar) "دبلج تاني" else "Dub again"
                        else -> if (ar) "كمّل من مكان ما وقفت" else "Continue where it stopped"
                    }, fontSize = 12.sp)
                } else OutlinedButton(onClick = onContinue, modifier = Modifier.weight(1f).testTag("dubcontrol.continue.$id")) {
                    Text(if (ar) "طبّق الصياغة الجديدة (الأصوات المحفوظة تفضل)" else "Apply new wording (saved voices stay)", fontSize = 12.sp)
                }
                if (row.video.hasDubbedAudio) OutlinedButton(onClick = onPlay, modifier = Modifier.weight(1f).testTag("dubcontrol.play.$id")) {
                    Text(if (ar) "شغّل" else "Play", fontSize = 12.sp)
                }
            }
            if (onContinueOffline != null && row.canContinue && row.status != DubStatus.RUNNING && row.status != DubStatus.COMPLETE) {
                val fresh = !row.hasCheckpoint && row.doneLines == 0
                OutlinedButton(onClick = onContinueOffline, modifier = Modifier.fillMaxWidth().testTag("dubcontrol.offline.$id")) {
                    Text(if (fresh) (if (ar) "ابدأ دبلجة محلية بالكامل (متحدثين + أصوات الموبايل)" else "Start a fully local dub (speakers + phone voices)")
                        else (if (ar) "كمّل بأصوات الموبايل (من غير كوتا ولا إنترنت)" else "Continue with the phone's voices (no quota, no internet)"), fontSize = 12.sp)
                }
            }
            if (row.video.hasDubbedAudio) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onExport(DubExportKind.AUDIO) }, modifier = Modifier.weight(1f).testTag("dubcontrol.export.audio.$id")) {
                        Text(if (ar) "صوت الدبلجة" else "Dub audio", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { onExport(DubExportKind.VIDEO) }, modifier = Modifier.weight(1f).testTag("dubcontrol.export.video.$id")) {
                        Text(if (ar) "فيديو مدبلج" else "Dubbed video", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { onExport(DubExportKind.SRT) }, modifier = Modifier.weight(1f).testTag("dubcontrol.export.srt.$id")) {
                        Text(if (ar) "SRT ثنائي" else "Bilingual SRT", fontSize = 11.sp)
                    }
                }
                exportNote?.let { Text(it, fontSize = 11.sp, color = V2.Mint) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (row.hasCheckpoint) TextButton(onClick = onRestart, modifier = Modifier.testTag("dubcontrol.restart.$id")) {
                    Text(if (ar) "ابدأ من الأول" else "Restart", fontSize = 12.sp, color = V2.Danger)
                }
                if (row.video.hasDubbedAudio) TextButton(onClick = onRemoveAudio, modifier = Modifier.testTag("dubcontrol.remove.$id")) {
                    Text(if (ar) "امسح صوت الدبلجة" else "Delete dubbed audio", fontSize = 12.sp, color = V2.Danger)
                }
            }
        }
    }
}

private fun providerName(provider: String?) = when (provider) {
    DubProvider.GEMINI.id -> "Gemini"
    DubProvider.AZURE.id -> "Azure"
    DubProvider.ANDROID.id -> "Android"
    DubProvider.SUPERTONIC.id -> "Supertonic 3"
    null, "" -> "—"
    else -> provider
}

/** What a fully local dub needs, with a download button for whatever is missing. */
@Composable
private fun LocalDubStatus(ar: Boolean, voices: Boolean, speakers: Boolean, voicesRunning: Boolean, speakersRunning: Boolean,
                           voicesDone: Long, speakersDone: Long) {
    val ctx = LocalContext.current.applicationContext
    GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("dubcontrol.local")) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (ar) "الدبلجة المحلية (من غير إنترنت ولا كوتا)" else "Local dubbing (no internet, no quota)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (voices) (if (ar) "✓ أصوات الموبايل جاهزة" else "✓ Phone voices ready")
                    else if (voicesRunning) (if (ar) "بتتنزّل… ${voicesDone / 1_000_000} ميجا" else "Downloading… ${voicesDone / 1_000_000} MB")
                    else (if (ar) "✗ أصوات الموبايل مش متنزّلة" else "✗ Phone voices not downloaded"),
                    fontSize = 12.sp, color = if (voices) V2.Mint else V2.Gold, modifier = Modifier.weight(1f))
                if (!voices && !voicesRunning) TextButton(onClick = { com.ahcrazy.video2.data.dubbing.SupertonicDownload.start(ctx) }) { Text(if (ar) "نزّل" else "Download", fontSize = 12.sp) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (speakers) (if (ar) "✓ نموذج كشف المتحدثين جاهز" else "✓ Speaker model ready")
                    else if (speakersRunning) (if (ar) "بيتنزّل… ${speakersDone / 1_000_000} ميجا" else "Downloading… ${speakersDone / 1_000_000} MB")
                    else (if (ar) "✗ نموذج كشف المتحدثين مش متنزّل (لازم لفيديو لسه ما اتحلّلش)" else "✗ Speaker model not downloaded (needed for a video not analysed yet)"),
                    fontSize = 12.sp, color = if (speakers) V2.Mint else V2.Gold, modifier = Modifier.weight(1f))
                if (!speakers && !speakersRunning) TextButton(onClick = { com.ahcrazy.video2.data.dubbing.SpeakerModel.start(ctx) }) { Text(if (ar) "نزّل" else "Download", fontSize = 12.sp) }
            }
            Text(if (ar) "الزرار «دبلجة محلية» تحت كل فيديو بيستخدم الاتنين: بيحدّد مين بيتكلم من الصوت نفسه ويدبلج بأصوات الموبايل، رجالة للرجالة وستات للستات."
                else "The local-dub button under each video uses both: it finds who speaks from the audio and dubs with the phone voices, male for men and female for women.",
                fontSize = 11.sp, color = V2.TextDim)
        }
    }
}
