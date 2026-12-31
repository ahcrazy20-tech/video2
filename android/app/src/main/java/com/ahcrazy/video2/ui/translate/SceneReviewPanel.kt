package com.ahcrazy.video2.ui.translate

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.core.model.TranslationMode
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.core.util.ArabicStyle
import com.ahcrazy.video2.core.util.Glossary
import com.ahcrazy.video2.core.util.SceneReviewProposal
import com.ahcrazy.video2.core.util.SceneReviewRules
import com.ahcrazy.video2.data.offline.OfflineModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Local diagnostics are always read-only. Gemini can be invoked only from a confirmed UI action. */
@Composable
internal fun SceneReviewPanel(job: TranslationJob, cues: List<SubCue>, ar: Boolean,
                              onApply: (List<SceneReviewProposal.Change>) -> Unit) {
    if (job.mode != TranslationMode.ON_DEVICE || job.phase != TranslationPhase.DONE ||
        OfflineModel.translatorForJob(job.offlineModel)?.isHymt3 != true || cues.isEmpty()) return
    val app = (LocalContext.current as android.app.Activity).app()
    val scope = rememberCoroutineScope()
    val target = SubLang.of(job.targetLang)
    val glossaryText = app.translations.glossaryText
    val glossary = remember(glossaryText, target) { Glossary.parse(Glossary.forPrompt(glossaryText, target.code)) }
    val egyptian = target == SubLang.AR && job.arabicStyle == ArabicStyle.EGYPTIAN.id
    val report = remember(cues, target, glossary, egyptian) { SceneReviewRules.inspect(cues, target.code, glossary, egyptian = egyptian) }
    val request = remember(cues, target, glossary, job.arabicStyle) {
        SceneReviewProposal.request(cues, target.code, target.englishName,
            if (target == SubLang.AR) ArabicStyle.of(job.arabicStyle).instruction else "", glossary, egyptian)
    }
    var consent by remember(job.id) { mutableStateOf(false) }
    var task by remember(job.id) { mutableStateOf<Job?>(null) }
    var running by remember(job.id) { mutableStateOf(false) }
    var message by remember(job.id) { mutableStateOf("") }
    var pending by remember(job.id) { mutableStateOf<List<SceneReviewProposal.Change>>(emptyList()) }
    var selected by remember(job.id) { mutableStateOf<Set<Int>>(emptySet()) }
    val geminiReady = app.settings.hasKey("gemini")

    Column {
        Text(if (ar) "المراجعة المحلية: ${report.totalFlagged} سطر محتاج تحقق (مش بالضرورة خطأ)"
            else "Local checks: ${report.totalFlagged} lines worth checking (not necessarily wrong)", fontSize = 11.sp)
        if (report.selected.isNotEmpty()) Text((if (ar) "أسطر مقترحة: " else "Suggested lines: ") +
            report.selected.take(10).joinToString { "#${it.cueIndex + 1}" } +
            if (report.selected.size > 10) (if (ar) " وغيرها" else " and more") else "", fontSize = 11.sp)
        if (running) TextButton(onClick = { task?.cancel() }) { Text(if (ar) "إلغاء المراجعة" else "Cancel review") }
        else if (request != null) {
            TextButton(enabled = geminiReady, onClick = { consent = true }) {
                Text(if (ar) "مراجعة ${request.positions.size} سطر مع Gemini (اختياري)"
                    else "Review ${request.positions.size} lines with Gemini (optional)")
            }
            if (!geminiReady) Text(if (ar) "لو عايز مراجعة سحابية، ضيف مفتاح Gemini في الإعدادات." else
                "Add a Gemini key in Settings only if you want cloud review.", fontSize = 11.sp)
        }
        if (message.isNotBlank()) Text(message, fontSize = 11.sp)
    }
    if (consent && request != null) AlertDialog(
        onDismissRequest = { consent = false },
        title = { Text(if (ar) "مراجعة سحابية اختيارية" else "Optional cloud review") },
        text = { Text(if (ar) "هيتبعت لـ Gemini نص ${request.positions.size} سطر مختار، والترجمة الحالية والمصطلحات المرتبطة والسطر المجاور عند الحاجة. مفيش صوت أو فيديو هيتبعت. ممكن يستهلك حصة API. مش هيتغير أي نص إلا لو وافقت على الاقتراحات بعد المراجعة."
            else "Send ${request.positions.size} selected source/translated lines, relevant glossary and adjacent source context to Gemini. No audio or video is sent. This uses API quota. Nothing changes until you accept suggestions.") },
        dismissButton = { TextButton(onClick = { consent = false }) { Text(if (ar) "إلغاء" else "Cancel") } },
        confirmButton = { TextButton(onClick = {
            consent = false
            running = true
            message = ""
            // Copy the source snapshot because review may outlive an in-screen edit.
            val snapshot = cues.map { it.copy() }
            val captured = request
            task = scope.launch {
                try {
                    pending = SceneReviewProposal.review(snapshot, captured, consented = true) { system, user ->
                        app.translations.askProvider("gemini", system, user, limitMs = 45_000L).text
                    }
                    selected = emptySet()
                    if (pending.isEmpty()) message = if (ar) "مفيش اقتراحات صالحة؛ النص زي ما هو." else "No valid suggestions; text unchanged."
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { message = if (ar) "المراجعة مش متاحة دلوقتي؛ النص زي ما هو." else "Review unavailable; text unchanged." }
                finally { running = false }
            }
        }) { Text(if (ar) "موافق، ابعت النص" else "Consent and send") } }
    )
    if (pending.isNotEmpty()) AlertDialog(
        onDismissRequest = { pending = emptyList(); selected = emptySet() },
        title = { Text(if (ar) "اختار التصحيحات اللي توافق عليها" else "Choose the suggestions to accept") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(pending, key = { it.position }) { change ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = change.position in selected, onCheckedChange = { checked ->
                            selected = if (checked) selected + change.position else selected - change.position
                        })
                        Column {
                            Text("#${change.before.index + 1}: ${change.before.original}", fontSize = 12.sp)
                            Text(change.before.translated, fontSize = 12.sp)
                            Text(change.revised, fontSize = 14.sp)
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = { pending = emptyList(); selected = emptySet() }) { Text(if (ar) "رفض" else "Discard") } },
        confirmButton = { TextButton(enabled = selected.isNotEmpty(), onClick = {
            onApply(pending.filter { it.position in selected })
            pending = emptyList(); selected = emptySet()
        }) { Text(if (ar) "حفظ المختار" else "Save selected") } }
    )
}
