package com.ahcrazy.video2.ui.translate

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.OfflinePreset
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.EtaTracker
import com.ahcrazy.video2.core.util.SpeechRun
import com.ahcrazy.video2.core.util.SpeedAdvice
import com.ahcrazy.video2.data.offline.OfflineModel
import com.ahcrazy.video2.data.offline.OfflineWorkKind
import com.ahcrazy.video2.data.offline.SpeedReport
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.components.PickerRow
import com.ahcrazy.video2.ui.theme.V2
import java.util.Locale
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val EXAMPLE_MINUTES = 10

private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.1f", ms / 1000.0)

private fun modelName(id: String) = (OfflineModel.speechModels + OfflineModel.translators).firstOrNull { it.id == id }?.label ?: id

private fun modeName(run: SpeechRun, ar: Boolean): String {
    val device = if (run.gpu) "GPU (Vulkan)" else if (ar) "المعالج" else "CPU"
    val quality = if (run.fast) { if (ar) "سريع" else "fast" } else { if (ar) "دقيق" else "accurate" }
    return "$device · $quality"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeedTestSheet(app: Video2Application, ar: Boolean, videos: List<SavedVideo>, onDismiss: () -> Unit) {
    val state by app.speedTest.state.collectAsStateWithLifecycle()
    val work by app.offlineWork.status.collectAsStateWithLifecycle()
    val installed by app.offlineModels.models.collectAsStateWithLifecycle()
    val usable = videos.filter { it.kind != MediaKind.HLS && it.kind != MediaKind.DASH }
    val speechModels = remember(installed) {
        OfflineModel.speechModels.filter { !it.isMoonshine && !it.isQwen && app.offlineModels.ready(it) && app.offlineModels.compatible(it) }
    }
    var videoId by remember { mutableStateOf<String?>(null) }
    var speechId by remember { mutableStateOf<String?>(null) }
    var applied by remember { mutableStateOf(false) }
    var gpuBlocked by remember(state) { mutableStateOf(app.speedTest.gpuBlocked) }
    val video = usable.firstOrNull { it.id == videoId } ?: usable.firstOrNull()
    val speech = speechModels.firstOrNull { it.id == speechId }
        ?: speechModels.firstOrNull { it == app.offlineModels.defaultSpeech } ?: speechModels.firstOrNull()
    val running = work?.kind == OfflineWorkKind.SPEED_TEST

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
            Text(if (ar) "اختبار سرعة الجهاز" else "Device speed test", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(if (ar) "بيجرّب التفريغ على حوالي ٣٠ ثانية من فيديو محفوظ، والترجمة على جمل تجريبية. ممكن ياخد كام دقيقة والموبايل يسخن شوية؛ مش بيغيّر أي ملف أو مهمة." else
                "Times transcription on about 30 seconds of a saved video, and translation on sample sentences. It can take a few minutes and warm the phone; no file or job is changed.",
                fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            if (speechModels.isEmpty()) Text(if (ar) "نزّل موديل تفريغ Whisper الأول من «الموديلات المحلية»." else
                "Install a Whisper speech model first.", color = V2.Gold, fontSize = 12.sp)
            if (video == null) Text(if (ar) "محتاج فيديو محفوظ في المكتبة (مش بث)." else "Save a video to the library first (not a stream).",
                color = V2.Gold, fontSize = 12.sp)
            if (video != null && speech != null && !running) {
                PickerRow(if (ar) "الفيديو (يفضل فيه كلام)" else "Video (one with speech)", video, usable, { it.title }) { videoId = it.id }
                PickerRow(if (ar) "موديل التفريغ" else "Speech model", speech, speechModels, { it.label }) { speechId = it.id }
                Button(enabled = work == null, onClick = { applied = false; app.speedTest.start(video, speech) },
                    modifier = Modifier.fillMaxWidth()) { Text(if (ar) "ابدأ الاختبار" else "Start test") }
                if (work != null) Text(if (ar) "فيه مهمة أوفلاين شغالة؛ استنى تخلص." else "Another offline task is running.",
                    fontSize = 11.sp, color = V2.Gold)
            }
            if (running) {
                LinearProgressIndicator(progress = { (work?.progress ?: 0.0).toFloat() }, Modifier.fillMaxWidth().padding(vertical = 8.dp), color = V2.Accent)
                Text(stepName(state.step, ar), fontSize = 12.sp)
                OutlinedButton(enabled = work?.stopping != true, onClick = { app.speedTest.cancel() }) { Text(if (ar) "إيقاف" else "Stop") }
            }
            state.issue?.let { Text(it.text(ar), fontSize = 12.sp, color = V2.Danger, modifier = Modifier.padding(top = 6.dp)) }
            if (state.cancelled) Text(if (ar) "الاختبار اتوقف." else "Test stopped.", fontSize = 12.sp, color = V2.Gold)
            if (gpuBlocked && !running) {
                Text(if (ar) "آخر تجربة للـGPU قفلت التطبيق، فبنتخطّاه." else "The last GPU run closed the app, so it is skipped.",
                    fontSize = 11.sp, color = V2.Gold, modifier = Modifier.padding(top = 6.dp))
                TextButton(onClick = { app.speedTest.allowGpuAgain(); gpuBlocked = false }) { Text(if (ar) "جرّب الـGPU تاني" else "Try the GPU again") }
            }
            state.report?.takeIf { !running }?.let { report ->
                SpeedResults(report, ar)
                val best = SpeedAdvice.bestSpeech(report.speech)
                if (best != null) {
                    Button(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), onClick = {
                        // The same remembered choices the "new job" sheet reads when it opens.
                        app.getSharedPreferences("translate-choices", Context.MODE_PRIVATE).edit()
                            .putString("mode", "ON_DEVICE").putString("speech", best.model).putBoolean("fast", best.fast)
                            .putString("preset", (if (best.gpu) OfflinePreset.VULKAN else OfflinePreset.CPU).name).apply()
                        applied = true
                    }) { Text(if (ar) "استخدم إعدادات التفريغ المقترحة" else "Use the suggested speech settings") }
                    if (applied) Text(if (ar) "اتحفظت، وهتلاقيها متختارة في المهمة الجديدة." else "Saved; the next new job starts with them.",
                        fontSize = 11.sp, color = V2.Mint)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun stepName(step: String, ar: Boolean): String {
    val parts = step.split(':')
    return when (parts.first()) {
        "audio" -> if (ar) "تجهيز مقطع صوت…" else "Preparing an audio clip…"
        "speech" -> {
            val label = modeName(SpeechRun("", parts.getOrNull(1) == "gpu", parts.getOrNull(2) == "fast", 0, null), ar)
            if (ar) "تفريغ: $label" else "Transcribing: $label"
        }
        "translate" -> if (ar) "ترجمة: ${modelName(parts.drop(1).joinToString(":"))}" else "Translating: ${modelName(parts.drop(1).joinToString(":"))}"
        else -> if (ar) "بدء…" else "Starting…"
    }
}

@Composable
private fun SpeedResults(report: SpeedReport, ar: Boolean) {
    val best = SpeedAdvice.bestSpeech(report.speech)
    GlassCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column {
            Text(if (ar) "آخر نتيجة · ${modelName(report.speechModel)}" else "Last result · ${modelName(report.speechModel)}",
                fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(report.videoTitle, fontSize = 11.sp, color = V2.TextDim, maxLines = 1)
            report.speech.forEach { run ->
                val speed = SpeedAdvice.speed(report.clipMs, run)
                val result = if (speed == null) { if (ar) "فشل" else "failed" } else {
                    val times = String.format(Locale.ROOT, "%.1f", speed)
                    if (ar) "${seconds(run.runMs!!)} ث · ×$times من مدة الصوت" else "${seconds(run.runMs!!)} s · $times× realtime"
                }
                Text((if (run == best) "✓ " else "• ") + "${modeName(run, ar)}: $result", fontSize = 12.sp,
                    color = if (run == best) V2.Mint else V2.Text, modifier = Modifier.padding(top = 5.dp))
            }
            if (report.gpuSkipped) Text(if (ar) "• الـGPU ماتجربش (غير مدعوم أو الرام/الحرارة ماتسمحش)." else
                "• GPU not tested (unsupported, or memory/heat did not allow it).", fontSize = 11.sp, color = V2.TextDim)
            report.translation.forEach { run ->
                val result = run.runMs?.let {
                    if (ar) "${seconds(it / run.lines)} ث للسطر" else "${seconds(it / run.lines)} s per line"
                } ?: if (ar) "فشل" else "failed"
                Text("• ${modelName(run.model)}: $result", fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
            }
            if (best != null) {
                val translator = report.translation.filter { it.runMs != null }
                translator.ifEmpty { listOf(null) }.forEach { run ->
                    SpeedAdvice.estimateSeconds(EXAMPLE_MINUTES, report.clipMs, best, run)?.let { total ->
                        val with = run?.let { modelName(it.model) } ?: if (ar) "التفريغ فقط" else "speech only"
                        Text(if (ar) "تقدير فيديو $EXAMPLE_MINUTES دقايق ($with): ${EtaTracker.text(total, true)}" else
                            "$EXAMPLE_MINUTES-minute video ($with): ${EtaTracker.text(total, false)}",
                            fontSize = 12.sp, color = V2.Gold, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                if (best.fast) Text(if (ar) "الوضع السريع أسرع لكنه ممكن يغلط أكتر؛ قارن النص تحت." else
                    "Fast mode is quicker but can make more mistakes; compare the text below.", fontSize = 11.sp, color = V2.TextDim)
            }
            if (report.translation.size > 1) Text(if (ar) "Firefox أسرع غالبًا لكنه أقل فهمًا للسياق من Hy‑MT2." else
                "Firefox is usually quicker but follows context less well than Hy‑MT2.", fontSize = 11.sp, color = V2.TextDim)
            report.speech.filter { it.text.isNotBlank() }.forEach { run ->
                Text("${modeName(run, ar)}:", fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                Text(run.text, fontSize = 11.sp, color = V2.TextDim)
            }
        }
    }
}
