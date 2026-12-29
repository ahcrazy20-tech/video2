package com.ahcrazy.video2.ui.dubbing

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import com.ahcrazy.video2.core.dubbing.DubLine
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.ui.theme.EqualizerBars
import com.ahcrazy.video2.ui.theme.pressScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.core.dubbing.DubPlan
import com.ahcrazy.video2.core.dubbing.MAX_DUB_SECONDS
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.QUOTA_WAIT_CHOICES
import com.ahcrazy.video2.core.dubbing.QuotaMode
import com.ahcrazy.video2.core.dubbing.stepQuotaWait
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.geminiPresets
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.data.dubbing.GeminiRoutingEvent
import com.ahcrazy.video2.data.dubbing.GeminiAttempt
import com.ahcrazy.video2.data.dubbing.GeminiKeyInfo
import com.ahcrazy.video2.data.dubbing.LaneError.Kind as LaneKind
import com.ahcrazy.video2.data.dubbing.TtsProgress
import com.ahcrazy.video2.data.dubbing.sharedProjectGroups
import com.ahcrazy.video2.data.dubbing.GeminiStage
import com.ahcrazy.video2.data.dubbing.describe
import com.ahcrazy.video2.data.dubbing.GeminiStep
import com.ahcrazy.video2.data.dubbing.GeminiTask
import com.ahcrazy.video2.ui.theme.V2

internal data class GeminiPanelState(val configured: Boolean = false, val inputError: String? = null,
                                    val direction: GeminiDirection? = null, val stage: GeminiStage? = null,
                                    val keyError: String? = null,
                                    val alternates: Map<GeminiTask, GeminiDubModel> = emptyMap(),
                                    val waiting: GeminiRoutingEvent.Waiting? = null,
                                    val route: GeminiRouteInfo? = null, val keyNote: GeminiRoutingEvent.KeySwitched? = null,
                                    val usingGroq: Boolean = false, val groqWaitSeconds: Int = 0,
                                    val resumed: Int = 0, val analysisRestored: Boolean = false,
                                    val keyCount: Int = 0, val groqReady: Boolean = false,
                                    val savedSteps: Int = 0, val overloaded: GeminiRoutingEvent.Overloaded? = null,
                                    val attempts: List<GeminiAttempt> = emptyList(), val canRetryNow: Boolean = false,
                                    val lanes: TtsProgress? = null, val keys: List<GeminiKeyInfo> = emptyList(),
                                    val studio: LineStudio? = null)

/** Which key and model the current request really uses (index is 0-based). */
internal data class GeminiRouteInfo(val task: GeminiTask, val model: GeminiDubModel, val keyIndex: Int, val keyCount: Int)

@Composable
internal fun GeminiDubbingControls(ar: Boolean, state: GeminiPanelState, plan: DubPlan?, loading: Boolean, busy: Boolean,
                                    options: GeminiOptions, onOptions: (GeminiOptions) -> Unit,
                                    onDirection: (GeminiDirection) -> Unit, onSettings: (() -> Unit)?,
                                    onResume: () -> Unit = {}, onRetrySkipped: () -> Unit = {}, onRetryNow: () -> Unit = {},
                                    nameKey: String = "") {
    var review by remember { mutableStateOf(false) }
    Text(if (ar) "كادر بيختار صوت ثابت لكل متحدث وبيحاكي طريقة كلامه وضحكه أو تنهيدته لما تكون واضحة. دي أصوات جاهزة، مش استنساخ."
        else "Kadr casts a consistent stock voice per speaker and follows audible delivery and reactions. It doesn't clone voices.",
        style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
    Text(if (ar) "الفيديو الطويل بيتحلّل على أجزاء. حد الدبلجة على الجهاز ${MAX_DUB_SECONDS / 3600} ساعة، حسب مساحة التخزين وحصة Gemini."
        else "Long videos are analyzed in parts. The on-device dubbing limit is ${MAX_DUB_SECONDS / 3600} hours, subject to storage and Gemini quota.",
        style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
    if (!loading && !state.configured) {
        Text(state.keyError ?: if (ar) "أضف مفتاحك من Google AI Studio. اشتراك Gemini Pro لوحده مش مفتاح."
            else "Add your Google AI Studio key. A Gemini Pro subscription alone isn't an API key.",
            style = MaterialTheme.typography.bodySmall, color = V2.Gold)
    }
    if (!loading && !busy && onSettings != null) {
        OutlinedButton(onClick = onSettings, modifier = Modifier.fillMaxWidth().testTag("dubbing.gemini.settings")) {
            Text(if (state.configured) {
                if (ar) "اختبر مفتاح Gemini في الإعدادات" else "Test Gemini key in Settings"
            } else if (ar) "افتح إعدادات مفتاح Gemini" else "Open Gemini key settings")
        }
    }
    if (!loading && state.configured) {
        Text(if (ar) {
            "مفاتيح Gemini: ${state.keyCount}" + (if (state.keyCount > 1) " (بنبدّل بينهم لما واحد يوصل للحد)" else " (تقدر تضيف مفاتيح احتياطية من الإعدادات)") +
                " · " + (if (state.groqReady) "Groq جاهز كاحتياطي أخير" else "مفيش مفتاح Groq: ضيفه عشان الدبلجة تكمّل لو الحصة خلصت")
        } else {
            "Gemini keys: ${state.keyCount}" + (if (state.keyCount > 1) " (rotating at each limit)" else " (add backups in Settings)") +
                " · " + (if (state.groqReady) "Groq ready as the last fallback" else "No Groq key: add one to finish if the quota runs out")
        }, style = MaterialTheme.typography.bodySmall, color = V2.TextDim, modifier = Modifier.testTag("dubbing.gemini.keys"))
    }
    state.inputError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = V2.Danger) }
    if (state.configured && state.inputError == null && plan != null) {
        val enabled = !loading && !busy
        GeminiToggle("accent", if (ar) "نطق مصري للنص العربي" else "Egyptian pronunciation for Arabic text",
            options.egyptianArabic, enabled) { onOptions(options.copy(egyptianArabic = it)) }
        PronunciationButton(ar, enabled)
        GeminiToggle("reactions", if (ar) "ردود الفعل المسموعة (ضحك، تنهيدة…)" else "Audible vocal reactions (laughs, sighs…)",
            options.reactions, enabled) { onOptions(options.copy(reactions = it)) }
        Text(if (ar) "المعاينة الأولى بتحلّل أجزاء الصوت حوالين السطور، وبتولّد عيّنة قصيرة بس. الدبلجة الكاملة ممكن تحتاج لحد ${plan.lines.size} طلب توليد، غير التحليل وإعادة المحاولة. الاستخدام حسب حصة وفوترة مشروعك، وجوجل ممكن تستخدم المدخلات لتحسين خدماتها في الحصة المجانية."
            else "The first preview analyzes audio around the subtitles, then generates only a short sample. A full dub may need up to ${plan.lines.size} speech requests before analysis and retries. Usage follows your project's quota and billing; Google may use free-tier inputs to improve its services.",
            style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
        GeminiToggle("audio", if (ar) "أسمح بإرسال الصوت الأصلي إلى Gemini للتحليل (من غير صورة الفيديو)."
            else "Allow Gemini to analyze the original audio (no video frames).", options.allowAudio, enabled) {
            onOptions(options.copy(allowAudio = it))
        }
        GeminiToggle("text", if (ar) "أسمح بإرسال نص العيّنة أو الترجمة إلى Gemini لتوليد الأصوات."
            else "Allow sending preview or subtitle text to Gemini to generate speech.", options.allowText, enabled) {
            onOptions(options.copy(allowText = it))
        }
        Text(if (ar) "لما موديل يوصل لحده أو السيرفر يبقى زحمة، بنجرّب تلقائي موديل تاني على نفس المفتاح وبعدين المفتاح اللي بعده، ومفتاح مبيتوقفش غير لما كل موديلاته تخلص."
            else "When a model reaches its limit or the server is busy, the next model on the same key is tried automatically, then the next key. A key is only stopped once all its models are spent.",
            style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
        SpeedControls(ar, state, options, enabled, onOptions, plan?.lines?.size ?: 0)
        QuotaControls(ar, options, enabled, onOptions)
        if (state.direction == null && state.savedSteps > 0 && !busy) {
            Text(if (ar) "فيه ${state.savedSteps} خطوة تحليل محفوظة من المحاولة اللي فاتت. الاستكمال هيكمّل من حيث وقف من غير ما يبدأ من الأول."
                else "${state.savedSteps} analysis steps are saved from the last attempt. Resuming continues where it stopped instead of starting over.",
                style = MaterialTheme.typography.bodySmall, color = V2.Mint)
            Button(onClick = onResume, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("dubbing.gemini.resume")) {
                Text(if (ar) "استكمل التحليل من حيث وقف" else "Resume analysis")
            }
        }
        if (state.canRetryNow && !busy) OutlinedButton(onClick = onRetryNow, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("dubbing.gemini.retryNow")) {
            Text(if (ar) "جرّب دلوقتي" else "Retry now")
        }
        if (state.attempts.isNotEmpty()) {
            Text(if (ar) "سجل المحاولات" else "Attempts log", style = MaterialTheme.typography.labelMedium, color = V2.TextDim)
            state.attempts.takeLast(6).forEach {
                Text("• " + it.describe(ar), style = MaterialTheme.typography.bodySmall, color = V2.TextDim, modifier = Modifier.testTag("dubbing.gemini.attempt"))
            }
        }
        Text(if (ar) "Flash-Lite للتحليل وFlash-Lite TTS للصوت. لو Transcribe وقف، تحديد المتحدثين يبقى تقديري. البدائل مدرجة في Free Tier، لكن الاستخدام على نفس مشروع مفتاحك وحصته وفوترته."
            else "Flash-Lite for analysis and Flash-Lite TTS for speech. Speaker assignments are estimated if Transcribe stops. Alternatives are listed on the Free Tier but use the same project's quotas and billing.",
            style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
        state.direction?.let { direction ->
            val roles = direction.cast.size
            Text(if (ar) "اتوزّعت أصوات جاهزة على $roles مجموعة كلام، من غير تحديد هوية الأشخاص."
                else "Assigned stock voices to $roles speech groups, without identifying anyone.",
                style = MaterialTheme.typography.bodySmall, color = V2.Mint)
            if (direction.skippedScenes > 0) {
                Text(if (ar) "${direction.skippedScenes} مشهد ما اتحلّلش (النبرة هتبقى عادية فيه). تقدر تعيد محاولة المشاهد دي بس من غير ما تبدأ من الأول."
                    else "${direction.skippedScenes} scenes could not be analysed (neutral delivery there). You can retry just those scenes without starting over.",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold, modifier = Modifier.testTag("dubbing.gemini.skippedNote"))
                OutlinedButton(onClick = onRetrySkipped, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("dubbing.gemini.retrySkipped")) {
                    Text(if (ar) "أعد محاولة المشاهد المتخطاة (${direction.skippedScenes})" else "Retry skipped scenes (${direction.skippedScenes})")
                }
            }
            if (direction.cast.size == 1 && direction.estimatedCount > 0) Text(if (ar) "تحذير: تحديد المتحدثين فشل (من الصوت ومن النص)، فالدبلجة بصوت واحد. جرّب تاني بعد شوية أو غيّر الصوت يدوي."
                else "Warning: speaker detection failed (from audio and from text), so the dub uses a single voice. Try again later or change voices manually.",
                style = MaterialTheme.typography.bodySmall, color = V2.Danger)
            if (direction.uncertainCount > 0) Text(if (ar) "${direction.uncertainCount} سطر تحديد متحدثه مش واضح. تقدر تراجعه."
                else "${direction.uncertainCount} cues have uncertain speaker assignments. You can review them.",
                style = MaterialTheme.typography.bodySmall, color = V2.Gold)
            if (direction.estimatedCount > 0) Text(if (ar) "${direction.estimatedCount} سطر متحدثه تقديري من الموديل البديل. راجع توزيع الأصوات لو محتاج تصحيح."
                else "The alternate model estimated the speaker for ${direction.estimatedCount} cues. Review the cast if needed.",
                style = MaterialTheme.typography.bodySmall, color = V2.Gold)
            val unlinked = direction.cast.count { it.unlinked }
            if (unlinked > 0) Text(if (ar) "$unlinked مجموعة ما قدرناش نربطها بالأجزاء اللي قبلها. لو نفس الشخص ظهر تاني تقدر تدمج مجموعته من توزيع الأصوات."
                else "$unlinked groups couldn't be linked to earlier parts. If someone returns, you can merge their groups in voice review.",
                style = MaterialTheme.typography.bodySmall, color = V2.Gold)
            OutlinedButton(onClick = { review = true }, enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("dubbing.gemini.review")) {
                Text(if (ar) "راجع توزيع الأصوات" else "Review automatic casting")
            }
            if (review) GeminiCastDialog(ar, plan, direction, onDirection, options, state.studio, busy, nameKey) { review = false }
        }
    }
}

@Composable
private fun GeminiToggle(id: String, title: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled,
        role = Role.Checkbox, onValueChange = onChange).testTag("dubbing.gemini.$id"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = if (enabled) V2.Text else V2.TextDim)
    }
}

internal fun GeminiStage.label(ar: Boolean) = when (step) {
    GeminiStep.EXTRACT_AUDIO -> if (ar) "بنجهّز الصوت الأصلي على الجهاز…" else "Preparing original audio on your device…"
    GeminiStep.ASSIGN_SPEAKERS -> if (ar) "تمييز المتحدثين · جزء $part من $total" else "Identifying speakers · part $part of $total"
    GeminiStep.DIRECT_SCENES -> (if (ar) "تحليل النبرة وردود الفعل · مشهد $part من $total" else "Analyzing delivery · scene $part of $total") +
        (if (skipped > 0) (if (ar) " (اتخطّينا $skipped)" else " ($skipped skipped)") else "")
    GeminiStep.RETRY_SKIPPED -> if (ar) "إعادة محاولة المشاهد المتخطاة · $part من $total" else "Retrying skipped scenes · $part of $total"
    GeminiStep.WORDING_SCRIPT -> if (ar) "قبل الأصوات: إعادة صياغة السطور ومراجعة المعنى (نص بس، لحد 4 دقايق)…" else "Before the voices: rewriting the lines and checking the meaning (text only, up to 4 min)…"
    GeminiStep.WORDING_SHORTEN -> if (ar) "قبل الأصوات: تقصير السطور الطويلة (نص بس، لحد 4 دقايق)…" else "Before the voices: shortening long lines (text only, up to 4 min)…"
    GeminiStep.QUALITY_REVIEW -> if (ar) "فحص جودة الأصوات المتولّدة وإعادة الضعيف منها (لحد دقيقتين ونص)…" else "Checking the generated voices and redoing weak ones (up to 2.5 min)…"
    GeminiStep.ACTING_NOTES -> if (ar) "قبل الأصوات: كتابة توجيهات التمثيل (نص بس، لحد 3 دقايق)…" else "Before the voices: writing acting directions (text only, up to 3 min)…"
}

internal val GeminiStage.task: GeminiTask? get() = when (step) {
    GeminiStep.EXTRACT_AUDIO, GeminiStep.WORDING_SCRIPT, GeminiStep.WORDING_SHORTEN, GeminiStep.ACTING_NOTES, GeminiStep.QUALITY_REVIEW -> null
    GeminiStep.ASSIGN_SPEAKERS -> GeminiTask.SPEAKERS
    GeminiStep.DIRECT_SCENES, GeminiStep.RETRY_SKIPPED -> GeminiTask.SCENE
}

internal fun GeminiTask.label(ar: Boolean) = when (this) {
    GeminiTask.SPEAKERS -> if (ar) "تمييز المتحدثين" else "Speaker analysis"
    GeminiTask.SCENE -> if (ar) "تحليل النبرة" else "Scene direction"
    GeminiTask.SPEECH -> if (ar) "توليد الصوت" else "Speech generation"
}

private sealed interface GeminiEdit {
    data object Cast : GeminiEdit
    data object Lines : GeminiEdit
    data class Voice(val speaker: Int) : GeminiEdit
    data class Merge(val speaker: Int) : GeminiEdit
    data class Line(val cue: Int) : GeminiEdit
}

private fun defaultSpeakerLabel(id: Int, ar: Boolean) = if (ar) "متحدث $id" else "Speaker $id"
private fun registerLabel(register: GeminiRegister, ar: Boolean) = when (register) {
    GeminiRegister.MASCULINE -> if (ar) "صوت رجالي" else "Masculine voice"
    GeminiRegister.FEMININE -> if (ar) "صوت نسائي" else "Feminine voice"
    GeminiRegister.UNKNOWN -> if (ar) "مش واضح · اختيار احتياطي" else "Unclear · fallback voice"
}

@Composable
private fun GeminiCastDialog(ar: Boolean, plan: DubPlan, direction: GeminiDirection, onChange: (GeminiDirection) -> Unit,
                             options: GeminiOptions, studio: LineStudio?, busy: Boolean, nameKey: String, onDismiss: () -> Unit) {
    var edit by remember { mutableStateOf<GeminiEdit>(GeminiEdit.Cast) }
    val namesContext = androidx.compose.ui.platform.LocalContext.current
    val namesStore = remember { SpeakerNames(namesContext) }
    var namesRev by remember { mutableIntStateOf(0) }
    var renaming by remember { mutableStateOf(false) }
    // Reading the counter makes every label below refresh after a rename.
    fun speakerLabel(id: Int, ar: Boolean): String = (if (namesRev >= 0) namesStore.get(nameKey, id) else null) ?: defaultSpeakerLabel(id, ar)
    val page = edit
    val examples = remember(plan, direction.matches) {
        buildMap {
            for (line in plan.lines) putIfAbsent(direction.matches.getValue(line.number).speaker, line.text)
        }
    }
    fun back() { when (page) {
        GeminiEdit.Cast -> onDismiss()
        GeminiEdit.Lines, is GeminiEdit.Voice -> edit = GeminiEdit.Cast
        is GeminiEdit.Line -> edit = GeminiEdit.Lines
        is GeminiEdit.Merge -> edit = GeminiEdit.Voice(page.speaker)
    } }
    val title = when (page) {
        GeminiEdit.Cast -> if (ar) "توزيع الأصوات" else "Voice cast"
        GeminiEdit.Lines -> if (ar) "المتحدث لكل سطر" else "Speaker for each cue"
        is GeminiEdit.Voice -> speakerLabel(page.speaker, ar)
        is GeminiEdit.Line -> if (ar) "السطر ${page.cue}" else "Line ${page.cue}"
        is GeminiEdit.Merge -> if (ar) "ادمج المتحدث ${page.speaker} مع…" else "Merge speaker ${page.speaker} into…"
    }
    AlertDialog(onDismissRequest = ::back, title = { Text(title) }, confirmButton = {
        TextButton(onClick = ::back) { Text(if (ar) "رجوع" else "Back") }
    }, text = {
        key(page) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 310.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                when (page) {
                    GeminiEdit.Cast -> {
                        item { TextButton(onClick = { edit = GeminiEdit.Lines }, modifier = Modifier.testTag("dubbing.gemini.lines")) {
                            Text(if (ar) "صحّح متحدث في سطر" else "Correct a cue's speaker")
                        } }
                        items(direction.cast, key = { it.id }) { character ->
                            val choice = if (character.overridden) (if (ar) "اختيار يدوي" else "Manual choice")
                            else registerLabel(character.register, ar)
                            val link = if (character.unlinked) (if (ar) " · ربط غير مؤكد" else " · link unconfirmed") else ""
                            ReviewRow("cast.${character.id}", speakerLabel(character.id, ar) + link,
                                "\u2066${character.preset.name}\u2069 · $choice") {
                                edit = GeminiEdit.Voice(character.id)
                            }
                        }
                    }
                    GeminiEdit.Lines -> items(plan.lines.sortedByDescending {
                        direction.matches[it.number]?.let { match -> match.uncertain || match.estimated } == true
                    }, key = { it.number }) { line ->
                        val match = direction.matches.getValue(line.number)
                        val uncertain = when {
                            match.estimated -> if (ar) " · تقديري" else " · estimated"
                            match.uncertain -> if (ar) " · مش مؤكد" else " · uncertain"
                            else -> ""
                        }
                        val done = if (studio?.saved(options, line) == true) "✓ " else ""
                        ReviewRow("cue.${line.number}", "$done${line.number} · ${speakerLabel(match.speaker, ar)}$uncertain", line.text) {
                            edit = GeminiEdit.Line(line.number)
                        }
                    }
                    is GeminiEdit.Voice -> {
                        val character = direction.cast.first { it.id == page.speaker }
                        item {
                            ReviewRow("rename", if (ar) "سمّي المتحدث ده" else "Name this speaker",
                                namesStore.get(nameKey, page.speaker) ?: (if (ar) "اسم يظهر هنا بدل الرقم" else "A name shown here instead of the number")) { renaming = true }
                        }
                        if (direction.cast.size > 1) item {
                            ReviewRow("merge", if (ar) "نفس متحدث تاني؟ ادمج المجموعتين" else "Same person as another group? Merge",
                                examples[page.speaker].orEmpty()) { edit = GeminiEdit.Merge(page.speaker) }
                        }
                        item {
                            // One tap re-casts this speaker as the other gender; only this speaker's lines are spoken again.
                            val other = if (character.preset.register == GeminiRegister.FEMININE) GeminiRegister.MASCULINE else GeminiRegister.FEMININE
                            val used = direction.cast.map { it.preset.name }.toSet()
                            val pool = geminiPresets.filter { it.register == other }
                            ReviewRow("flip", if (ar) (if (other == GeminiRegister.MASCULINE) "اقلب لصوت راجل" else "اقلب لصوت ست")
                                else (if (other == GeminiRegister.MASCULINE) "Switch to a male voice" else "Switch to a female voice"),
                                if (ar) "بيتغير صوت المتحدث ده بس" else "Only this speaker changes") {
                                onChange(direction.withVoice(page.speaker, pool.firstOrNull { it.name !in used } ?: pool.first())); edit = GeminiEdit.Cast
                            }
                        }
                        val ordered = geminiPresets.sortedWith(compareBy({ it != character.preset }, { it.register != character.register }))
                        items(ordered, key = { it.name }) { preset ->
                            ReviewRow("voice.${preset.name}", preset.name, registerLabel(preset.register, ar)) {
                                onChange(direction.withVoice(page.speaker, preset)); edit = GeminiEdit.Cast
                            }
                        }
                    }
                    is GeminiEdit.Merge -> items(direction.cast.filter { it.id != page.speaker }, key = { it.id }) { character ->
                        ReviewRow("merge.${character.id}", "${speakerLabel(character.id, ar)} · ${character.preset.name}",
                            examples[character.id].orEmpty()) {
                            onChange(direction.mergeSpeaker(page.speaker, character.id)); edit = GeminiEdit.Cast
                        }
                    }
                    is GeminiEdit.Line -> {
                        val line = plan.lines.firstOrNull { it.number == page.cue }
                        if (line != null && studio != null) item(key = "studio") { LineStudioCard(ar, line, direction, options, studio, busy) }
                        item(key = "speakerTitle") {
                            Text(if (ar) "متحدث السطر ده" else "Speaker for this line", Modifier.padding(start = 6.dp, top = 8.dp),
                                style = MaterialTheme.typography.labelMedium, color = V2.TextDim)
                        }
                        items(direction.cast, key = { "c" + it.id }) { character ->
                        ReviewRow("assign.${character.id}", speakerLabel(character.id, ar), character.preset.name) {
                            onChange(direction.withSpeaker(page.cue, character.id)); edit = GeminiEdit.Lines
                        }
                        }
                    }
                }
            }
        }
    })
    val renamePage = edit
    if (renaming && renamePage is GeminiEdit.Voice) {
        var text by remember { mutableStateOf(namesStore.get(nameKey, renamePage.speaker).orEmpty()) }
        AlertDialog(onDismissRequest = { renaming = false }, title = { Text(if (ar) "اسم المتحدث" else "Speaker name") },
            text = { androidx.compose.material3.OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = {
                namesStore.set(nameKey, renamePage.speaker, text); namesRev++; renaming = false
            }) { Text(if (ar) "حفظ" else "Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
}

@Composable
private fun ReviewRow(id: String, title: String, detail: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)
        .testTag("dubbing.gemini.$id").padding(horizontal = 6.dp, vertical = 5.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = V2.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** What to do when Gemini's free speech quota runs out part-way (the choice is remembered, and can be changed for each dub). */
@Composable
private fun QuotaControls(ar: Boolean, options: GeminiOptions, enabled: Boolean, onOptions: (GeminiOptions) -> Unit) {
    Text(if (ar) "لو حصة Gemini خلصت في نص الدبلجة" else "If Gemini's quota runs out mid-dub", style = MaterialTheme.typography.labelMedium, color = V2.TextDim)
    val wait = options.quotaMode == QuotaMode.WAIT
    GeminiToggle("quotaWait", if (ar) "استنّى شوية وجرّب Gemini تاني (الأسطر اللي خلصت بتفضل محفوظة)"
        else "Wait a while, then try Gemini again (finished lines stay saved)", wait, enabled) {
        onOptions(options.copy(quotaMode = if (it) QuotaMode.WAIT else QuotaMode.SWITCH))
    }
    if (wait) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (ar) "مدة الانتظار قبل كل محاولة: ${options.quotaWaitMinutes} دقيقة" else "Wait before each retry: ${options.quotaWaitMinutes} min",
            Modifier.weight(1f).testTag("dubbing.gemini.quotaWaitMinutes"), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { onOptions(options.copy(quotaWaitMinutes = stepQuotaWait(options.quotaWaitMinutes, up = false))) },
            enabled = enabled && options.quotaWaitMinutes > QUOTA_WAIT_CHOICES.first()) { Text("−") }
        OutlinedButton(onClick = { onOptions(options.copy(quotaWaitMinutes = stepQuotaWait(options.quotaWaitMinutes, up = true))) },
            enabled = enabled && options.quotaWaitMinutes < QUOTA_WAIT_CHOICES.last()) { Text("+") }
    }
    Text(if (wait) (if (ar) "هيستنى (لحد 6 ساعات في المرة) ويكمّل بـ Gemini بنفس صوت كل متحدث. تقدر توقّف وتكمّل بعدين، السطور المحفوظة مش بتضيع."
            else "It waits (up to 6 hours per run) and carries on with Gemini, keeping each speaker's voice. You can stop and resume later; saved lines are kept.")
        else (if (ar) "لو خلصت الحصة هيحوّل فوراً للصوت البديل. المتحدث اللي لسه عليه سطور بينتقل كله لنفس الصوت البديل من أول سطر ليه (نفس الجنس)، عشان صوته ما يتغيّرش في النص."
            else "When the quota runs out it switches to the backup voice right away. Each speaker with lines left moves entirely to one backup voice from their first line (same gender), so their voice never changes midway."),
        style = MaterialTheme.typography.bodySmall, color = V2.TextDim, modifier = Modifier.testTag("dubbing.gemini.quotaNote"))
}

@Composable
private fun SpeedControls(ar: Boolean, state: GeminiPanelState, options: GeminiOptions, enabled: Boolean, onOptions: (GeminiOptions) -> Unit, lineCount: Int = 0) {
    Text(if (ar) "سرعة توليد الصوت" else "Speech speed", style = MaterialTheme.typography.labelMedium, color = V2.TextDim)
    Text(if (ar) "كل مفتاح مع كل موديل صوت بيشتغل في «مسار» لوحده وله حدّه المستقل. المسارات بتشتغل مع بعض وبتسحب من نفس قايمة السطور، فالسرعة بتزيد مع عدد المسارات."
        else "Each key with each speech model is its own lane with its own limit. Lanes run together and pull lines from one shared list, so speed grows with the number of lanes.",
        style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
    val speechOn = listOf(options.speechFlash, options.speechLite).count { it }
    GeminiToggle("speechFlash", "gemini-3.8-flash-tts", options.speechFlash, enabled && (speechOn > 1 || !options.speechFlash)) { onOptions(options.copy(speechFlash = it)) }
    GeminiToggle("speechLite", "gemini-3.8-flash-lite-tts", options.speechLite, enabled && (speechOn > 1 || !options.speechLite)) { onOptions(options.copy(speechLite = it)) }
    // Measured on real free-tier keys: every speech model allows 10 requests a day per key (one request = one line)
    // and only 3 a minute. So a day's capacity is about keys x models x 10 lines; the rest resumes after the reset.
    val keyCount = maxOf(state.keyCount, state.keys.size, 1)
    val capacity = keyCount * speechOn * 10
    Text(if (ar) "الحد المجاني من جوجل: 10 سطور في اليوم لكل موديل صوت لكل مفتاح (و3 في الدقيقة). سعتك النهاردة تقريباً $capacity سطر، والباقي بيكمّل بعد التجديد (الساعة 10 صباحاً بتوقيت مصر) أو على Groq."
        else "Google's free tier allows 10 lines a day per speech model per key (3 a minute). Today's capacity is about $capacity lines; the rest resumes after the reset or on Groq.",
        style = MaterialTheme.typography.bodySmall, color = V2.Gold, modifier = Modifier.testTag("dubbing.gemini.capacity"))
    if (lineCount > 0 && capacity > 0) {
        val days = (lineCount + capacity - 1) / capacity
        Text(if (ar) "الفيديو ده فيه $lineCount سطر، يعني تقريباً ${if (days <= 1) "يوم واحد" else "$days أيام"} بصوت Gemini المجاني لوحده (من غير الأصوات البديلة)."
            else "This video has $lineCount lines: about $days day(s) on free Gemini voices alone (without backup voices).",
            style = MaterialTheme.typography.bodySmall, color = V2.Gold, modifier = Modifier.testTag("dubbing.gemini.estimate"))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (ar) "أقصى عدد مسارات: ${options.parallelLanes}" else "Max parallel lanes: ${options.parallelLanes}",
            Modifier.weight(1f).testTag("dubbing.gemini.lanes"), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { onOptions(options.copy(parallelLanes = (options.parallelLanes - 1).coerceAtLeast(1))) },
            enabled = enabled && options.parallelLanes > 1) { Text("−") }
        OutlinedButton(onClick = { onOptions(options.copy(parallelLanes = (options.parallelLanes + 1).coerceAtMost(40))) },
            enabled = enabled && options.parallelLanes < 40) { Text("+") }
    }
    GeminiToggle("mixModels", if (ar) "اخلط الموديلات للسرعة (أسرع، بس نبرة المتحدث ممكن تتغيّر شوية بين السطور)"
        else "Mix models for speed (faster, a speaker's tone may shift slightly between lines)", options.mixModels, enabled) {
        onOptions(options.copy(mixModels = it))
    }
    if (!options.mixModels) Text(if (ar) "الوضع الحالي: موديل واحد لكل متحدث، الصوت أثبت. لو الفيديو فيه متحدث واحد، هيشتغل موديل واحد بكل المفاتيح."
        else "Now: one model per speaker, steadier voice. With a single speaker only one model runs (on all keys).",
        style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
    state.keys.takeIf { it.isNotEmpty() }?.let { keys ->
        keys.forEachIndexed { i, k ->
            val name = if (k.label.isNotBlank()) "\u2066${k.label}\u2069" else (if (ar) "مفتاح ${i + 1}" else "Key ${i + 1}")
            Text("• $name · " + (k.project?.let { if (ar) "مشروع \u2066$it\u2069" else "project $it" } ?: if (ar) "المشروع غير معروف (اختبر المفتاح من الإعدادات)" else "project unknown (test the key in Settings)"),
                style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
            if (ar) Text("   " + com.ahcrazy.video2.data.dubbing.keyStatusLine(
                com.ahcrazy.video2.data.dubbing.restsOf(com.ahcrazy.video2.core.net.UsageLedgers.shared, k.slot), System.currentTimeMillis()),
                style = MaterialTheme.typography.bodySmall, color = V2.Gold)
        }
        sharedProjectGroups(keys).forEach { group ->
            Text(if (ar) "تحذير: ${group.size} مفاتيح من نفس المشروع (${group.joinToString("، ") { it.label.ifBlank { it.slot } }}) بتشارك نفس الحصة، فبنحسبهم مسار واحد لكل موديل."
                else "Warning: ${group.size} keys share one project (${group.joinToString(", ") { it.label.ifBlank { it.slot } }}) and one quota, so they count as one lane per model.",
                style = MaterialTheme.typography.bodySmall, color = V2.Gold, modifier = Modifier.testTag("dubbing.gemini.sharedProject"))
        }
    }
}

/** Live view of the running lanes: who is active, how fast, and the estimate. */
@Composable
internal fun LaneStatusList(ar: Boolean, p: TtsProgress) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.testTag("dubbing.gemini.laneStatus")) {
        val now by androidx.compose.runtime.produceState(System.currentTimeMillis(), p.lanes.any { it.state == com.ahcrazy.video2.data.dubbing.LaneState.COOLING }) {
            while (p.lanes.any { it.state == com.ahcrazy.video2.data.dubbing.LaneState.COOLING }) {
                value = System.currentTimeMillis()
                kotlinx.coroutines.delay(1000)
            }
        }
        com.ahcrazy.video2.ui.TaskUsage(com.ahcrazy.video2.core.net.UsageStage.TTS, ar)
        Text(if (ar) "محاولات توليد الصوت في الجولة دي ${p.attempts}" else "Voice attempts this round ${p.attempts}",
            style = MaterialTheme.typography.bodySmall, color = V2.Text)
        val rate = if (p.linesPerMin > 0) "%.1f".format(p.linesPerMin) else "…"
        val eta = p.etaSeconds?.let { s -> if (s >= 90) "${(s + 30) / 60} ${if (ar) "د" else "min"}" else "$s ${if (ar) "ث" else "s"}" } ?: "…"
        Text(if (ar) "${p.done} من ${p.total} · $rate سطر/دقيقة · الباقي تقريباً $eta"
            else "${p.done} of ${p.total} · $rate lines/min · about $eta left", style = MaterialTheme.typography.bodySmall, color = V2.Text)
        if (p.requests > 0 && p.total > 0) {
            val per = "%.1f".format(p.total.toDouble() / p.requests)
            Text(if (ar) "الخطة: ${p.total} سطر في ${p.requests} دفعة (حوالي $per سطر في الطلب)" +
                    (if (p.badBatches > 0) " · ${p.badBatches} تجميعة اتقسمت لسطور لوحدها" else "")
                else "Plan: ${p.total} lines in ${p.requests} batches (about $per lines per request)" +
                    (if (p.badBatches > 0) " · ${p.badBatches} batches fell back to single lines" else ""),
                style = MaterialTheme.typography.bodySmall, color = V2.Text, modifier = Modifier.testTag("dubbing.gemini.batching"))
        }
        p.lanes.forEach { l ->
            val state = when (l.state) {
                com.ahcrazy.video2.data.dubbing.LaneState.ACTIVE -> if (l.busy) (if (ar) "شغال" else "working") else (if (ar) "جاهز" else "ready")
                com.ahcrazy.video2.data.dubbing.LaneState.COOLING -> {
                    val left = com.ahcrazy.video2.data.taskTime((l.untilMs - now + 999L) / 1000L)
                    if (ar) "إعادة المحاولة بعد $left" else "Retry in $left"
                }
                com.ahcrazy.video2.data.dubbing.LaneState.RETIRED -> if (ar) "وقف لحد التجديد" else "retired until reset"
            }
            Text("• ${if (ar) "مفتاح" else "key"} ${l.lane.key + 1} · \u2066${l.lane.model.id}\u2069 · $state · ${l.done}",
                style = MaterialTheme.typography.bodySmall, color = if (l.state == com.ahcrazy.video2.data.dubbing.LaneState.ACTIVE) V2.Mint else V2.Gold)
            l.error?.takeIf { l.state != com.ahcrazy.video2.data.dubbing.LaneState.ACTIVE || !l.busy }?.let { e ->
                Text("   ↳ ${laneErrorText(ar, e)}", style = MaterialTheme.typography.labelSmall, color = V2.TextDim)
            }
        }
        if (p.lanes.isNotEmpty() && p.lanes.all { it.state == com.ahcrazy.video2.data.dubbing.LaneState.RETIRED }) {
            val reset = p.lanes.map { it.untilMs }.filter { it > 0 }.minOrNull()?.let {
                java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(it)) }
            Text(if (ar) "كل مسارات Gemini للصوت وقفت (حصة اليوم خلصت أو الموديل مش متاح). أقرب موعد محتمل ${reset ?: "بكرة"} بتوقيتك." else
                "Every Gemini speech lane has stopped (daily quota used up or the model is unavailable). Earliest possible return around ${reset ?: "tomorrow"} your time.",
                style = MaterialTheme.typography.bodySmall, color = V2.Gold, modifier = Modifier.testTag("dubbing.gemini.allLanesStopped"))
        }
        if (p.otherModelLines > 0) Text(if (ar) "${p.otherModelLines} سطر اتولّد بموديل غير الأساسي للمتحدث."
            else "${p.otherModelLines} lines used a different model than their speaker's main one.", style = MaterialTheme.typography.bodySmall, color = V2.Gold)
    }
}

/** The last real reason a lane stopped or slowed: tells a per-minute limit from a daily one, a missing free quota or a missing model. */
internal fun laneErrorText(ar: Boolean, e: com.ahcrazy.video2.data.dubbing.LaneError): String {
    val id = e.quotaId?.let { " · $it" }.orEmpty()
    val value = e.quotaValue?.let { " · limit $it" }.orEmpty()
    return when (e.kind) {
        LaneKind.DAILY -> if (ar) "429 الحصة اليومية خلصت$id$value" else "429 daily quota used up$id$value"
        LaneKind.ZERO -> if (ar) "429 مفيش حصة مجانية للموديل ده على المفتاح$id$value" else "429 no free quota for this model on this key$id$value"
        LaneKind.PROJECT -> if (ar) "429 حد المشروع/الفوترة$id$value" else "429 project/billing cap$id$value"
        LaneKind.MINUTE -> if (ar) "429 حد الدقيقة${e.retryMs?.let { " · هنعيد بعد ${(it + 999) / 1000} ث" }.orEmpty()}$id" else "429 per-minute limit$id"
        LaneKind.UNKNOWN_LIMIT -> if (ar) "429 من غير تفاصيل، هنستنى ونجرب تاني" else "429 without details, waiting then retrying"
        LaneKind.MODEL_MISSING -> if (ar) "404 الموديل مش متاح للمفتاح ده" else "404 model not available for this key"
        LaneKind.KEY -> if (ar) "المفتاح مرفوض (${e.status ?: ""})" else "key rejected (${e.status ?: ""})"
        LaneKind.BUSY -> if (ar) "${e.status ?: ""} السيرفر مشغول" else "${e.status ?: ""} server busy"
        LaneKind.TIMEOUT, LaneKind.NETWORK -> if (ar) "الطلب اتأخر أو الاتصال قطع، بننقله لمسار تاني" else "request timed out or dropped, moved to another lane"
        LaneKind.OTHER -> if (e.status == 400) (if (ar) "400 الموديل رفض شكل الطلب، بننقل سطوره لموديل تاني" else "400 the model rejected the request, moving its lines to another model")
            else if (ar) "خطأ ${e.status ?: ""}" else "error ${e.status ?: ""}"
    }
}

/**
 * What the review studio needs from the dubbing session, so the dialog can play and redo one line without knowing about keys or files.
 * [play] makes the line if it isn't saved (one speech request), then plays it; with [regenerate] its saved speech is dropped first.
 */
internal class LineStudio(
    val saved: (GeminiOptions, DubLine) -> Boolean,
    val canRegenerate: (DubLine) -> Boolean,
    val play: suspend (options: GeminiOptions, line: DubLine, regenerate: Boolean, onPlaying: () -> Unit) -> Unit,
)

private enum class StudioPhase { IDLE, WORKING, PLAYING }

@Composable
private fun LineStudioCard(ar: Boolean, line: DubLine, direction: GeminiDirection, options: GeminiOptions, studio: LineStudio, busy: Boolean) {
    val scope = rememberCoroutineScope()
    var phase by remember(line.number) { mutableStateOf(StudioPhase.IDLE) }
    var error by remember(line.number) { mutableStateOf<String?>(null) }
    var tick by remember(line.number) { mutableIntStateOf(0) }
    var job by remember(line.number) { mutableStateOf<Job?>(null) }
    val saved = remember(tick, direction, options) { studio.saved(options, line) }
    val voice = remember(direction, line.number) {
        direction.matches[line.number]?.let { m -> direction.cast.firstOrNull { it.id == m.speaker } }
    }
    val tone = direction.performance[line.number]?.tone?.takeIf { it != GeminiTone.NATURAL }
    val status by animateColorAsState(if (saved) V2.Mint else V2.Gold, tween(300), label = "studio-status")
    val idle = phase == StudioPhase.IDLE
    fun run(regenerate: Boolean) {
        if (!idle || busy) return
        error = null
        phase = StudioPhase.WORKING
        job = scope.launch {
            try { studio.play(options, line, regenerate) { phase = StudioPhase.PLAYING } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.dubMessage(ar) }
            finally { phase = StudioPhase.IDLE; tick++ }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(V2.CardSoft)
        .animateContentSize(spring(dampingRatio = .85f)).padding(14.dp).testTag("dubbing.gemini.studio"),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(line.text, style = MaterialTheme.typography.bodyMedium)
        Text(listOfNotNull(voice?.let { defaultSpeakerLabel(it.id, ar) + " · \u2066" + it.preset.name + "\u2069" },
            tone?.let { (if (ar) "نبرة: " else "Tone: ") + it.name.lowercase() }).joinToString("  ·  "),
            style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(status))
            Text(if (saved) (if (ar) "الصوت جاهز ومحفوظ" else "Voice ready and saved")
                else (if (ar) "لسه ما اتولّدش: السماع هيستهلك طلب واحد من الحصة" else "Not made yet: listening costs one quota request"),
                style = MaterialTheme.typography.bodySmall, color = status)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { if (idle) run(false) else job?.cancel() }, enabled = !busy, modifier = Modifier.weight(1f).pressScale().testTag("dubbing.gemini.studio.play")) {
                when (phase) {
                    StudioPhase.WORKING -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = V2.Text)
                    StudioPhase.PLAYING -> EqualizerBars(true, Modifier.size(width = 20.dp, height = 16.dp), color = V2.Text)
                    StudioPhase.IDLE -> Icon(Icons.Filled.PlayArrow, contentDescription = null, Modifier.size(18.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(when (phase) {
                    StudioPhase.IDLE -> if (ar) "اسمع السطر" else "Listen"
                    StudioPhase.WORKING -> if (ar) "بيتولّد… (إلغاء)" else "Making… (cancel)"
                    StudioPhase.PLAYING -> if (ar) "بيشتغل… (إيقاف)" else "Playing… (stop)"
                })
            }
            OutlinedButton(onClick = { run(true) }, enabled = idle && !busy && saved && studio.canRegenerate(line),
                modifier = Modifier.pressScale().testTag("dubbing.gemini.studio.redo")) {
                Icon(Icons.Filled.Refresh, contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (ar) "ولّده تاني" else "Redo")
            }
        }
        AnimatedVisibility(error != null) {
            Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = V2.Danger)
        }
        Text(if (ar) "«ولّده تاني» بيستهلك طلب واحد بس للسطر ده. بعد ما ترضى عن الأسطر دوس «ابدأ الدبلجة» وهتستخدم الأسطر المحفوظة من غير ما تستهلك حصة."
            else "“Redo” spends just one request on this line. When you're happy, press Start dubbing and the saved lines are reused at no quota cost.",
            style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
    }
}
