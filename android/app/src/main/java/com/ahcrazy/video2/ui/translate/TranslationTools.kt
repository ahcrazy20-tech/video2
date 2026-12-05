package com.ahcrazy.video2.ui.translate

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.core.model.TranslationMode
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.core.util.EtaTracker
import com.ahcrazy.video2.core.util.Glossary
import com.ahcrazy.video2.core.util.SrtCodec
import com.ahcrazy.video2.data.TranslationManager
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Kept outside the screen so switching tabs does not restart the measurement. */
private val jobEta = EtaTracker()

/** "About N minutes left for this step", or null while there is nothing reliable to say. */
internal fun remainingText(job: TranslationJob, ar: Boolean, nowMs: Long): String? {
    val offline = job.mode == TranslationMode.ON_DEVICE
    // The overall progress value at which each measurable step ends.
    val end = when (job.phase) {
        TranslationPhase.EXTRACTING -> if (offline) 0.14 else null
        TranslationPhase.TRANSCRIBING -> if (offline) 0.59 else 0.40
        TranslationPhase.TRANSLATING -> if (offline) 0.96 else 0.95
        else -> null
    }
    if (end == null) { jobEta.forget(job.id); return null }
    val seconds = jobEta.remaining(job.id, job.phase.name, job.progress, end, nowMs) ?: return null
    val left = EtaTracker.text(seconds, ar)
    return if (ar) "المتبقي لهذه الخطوة: $left (تقديري)" else "This step: $left left (estimate)"
}

@Composable
internal fun GlossaryDialog(manager: TranslationManager, ar: Boolean, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(manager.glossaryText) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val importer = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) runCatching {
            val incoming = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().take(256 * 1024).toByteArray().toString(Charsets.UTF_8) }.orEmpty()
            // Merge by source word: the imported spelling wins over an existing one, nothing else is lost.
            text = Glossary.parse(text + "\n" + incoming).joinToString("\n") { "${it.source} = ${it.target}" }
        }
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (ar) "قاموس الأسماء والمصطلحات" else "Names and terms glossary") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (ar) "سطر لكل اسم بالشكل: الكلمة = ترجمتها. بيستخدمه الوضع السحابي وإعادة الترجمة." else
                    "One per line: term = translation. Used by cloud translation and retranslation.", fontSize = 12.sp, color = V2.TextDim)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp), minLines = 5, maxLines = 10,
                    placeholder = { Text("John = جون\nHogwarts = هوجوورتس") })
                val count = Glossary.parse(text).size
                Text(if (ar) "$count مدخل صالح (الحد ${Glossary.MAX_ENTRIES})" else "$count valid entries (max ${Glossary.MAX_ENTRIES})",
                    fontSize = 11.sp, color = V2.TextDim, modifier = Modifier.padding(top = 4.dp))
                androidx.compose.foundation.layout.Row {
                    TextButton(onClick = { importer.launch("text/*") }) { Text(if (ar) "استيراد من ملف" else "Import file") }
                    TextButton(enabled = text.isNotBlank(), onClick = {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(android.content.Intent.EXTRA_TEXT, text).putExtra(android.content.Intent.EXTRA_SUBJECT, "glossary")
                        runCatching { ctx.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text(if (ar) "تصدير / مشاركة" else "Export / share") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { manager.glossaryText = text; onDismiss() }) { Text(if (ar) "حفظ" else "Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (ar) "إلغاء" else "Cancel") } })
}

/** How many lines "this and the following" retranslates, including the chosen one. */
private const val RETRANSLATE_BLOCK = 10

/**
 * Edit one subtitle line, or ask a cloud model to translate it (or a short block) again.
 * Nothing is written until the person saves or confirms.
 */
@Composable
internal fun CueEditDialog(manager: TranslationManager, job: TranslationJob, cues: List<SubCue>, position: Int, ar: Boolean,
                           onSave: (List<SubCue>) -> Unit, onDismiss: () -> Unit) {
    val cue = cues[position]
    var original by remember(position) { mutableStateOf(cue.original) }
    var translated by remember(position) { mutableStateOf(cue.translated) }
    var busy by remember(position) { mutableStateOf(false) }
    var error by remember(position) { mutableStateOf<String?>(null) }
    var confirmBlock by remember(position) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val last = (position + RETRANSLATE_BLOCK - 1).coerceAtMost(cues.lastIndex)
    fun edited() = cues.mapIndexed { i, c -> if (i == position) c.copy(original = original, translated = translated) else c }
    fun retranslate(to: Int, apply: (List<String>) -> Unit) {
        busy = true
        error = null
        scope.launch {
            try { apply(manager.retranslateLines(job.id, edited(), position, to)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: if (ar) "تعذرت إعادة الترجمة" else "Retranslation failed" }
            finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("${SrtCodec.srtTime(cue.startSec)} ➔ ${SrtCodec.srtTime(cue.endSec)}", fontSize = 12.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (ar) "الأصلي / المُراجع" else "Original", fontSize = 11.sp, color = V2.TextDim)
                OutlinedTextField(original, { original = it }, Modifier.fillMaxWidth(), enabled = !busy)
                Spacer(Modifier.height(10.dp))
                Text(if (ar) "الترجمة" else "Translation", fontSize = 11.sp, color = V2.TextDim)
                OutlinedTextField(translated, { translated = it }, Modifier.fillMaxWidth(), enabled = !busy)
                if (job.mode == TranslationMode.ON_DEVICE) Text(
                    if (ar) "إعادة الترجمة سحابية: السطر والسطور اللي حواليه هتتبعت لمزود الترجمة." else
                        "Retranslation is online: this line and its neighbours are sent to your translation provider.",
                    fontSize = 11.sp, color = V2.Gold, modifier = Modifier.padding(top = 8.dp))
                TextButton(enabled = !busy && original.isNotBlank(), onClick = { retranslate(position) { translated = it.first() } }) {
                    Text(if (ar) "أعد ترجمة هذا السطر" else "Retranslate this line")
                }
                if (last > position) TextButton(enabled = !busy, onClick = { confirmBlock = true }) {
                    val count = last - position + 1
                    Text(if (ar) "أعد ترجمة $count سطور من هنا" else "Retranslate $count lines from here")
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = V2.Accent)
                error?.let { Text(it, fontSize = 11.sp, color = V2.Danger) }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { onSave(edited()) }) { Text(if (ar) "حفظ" else "Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (ar) "إلغاء" else "Cancel") } })
    if (confirmBlock) AlertDialog(onDismissRequest = { confirmBlock = false },
        title = { Text(if (ar) "استبدال ترجمة ${last - position + 1} سطور؟" else "Replace ${last - position + 1} translations?") },
        text = { Text(if (ar) "الترجمة الحالية للسطور دي، حتى لو عدلتها بإيدك، هتتغيّر وتتحفظ." else
            "The current translations of these lines, including manual edits, will be replaced and saved.") },
        confirmButton = { TextButton(onClick = {
            confirmBlock = false
            val base = edited()
            retranslate(last) { lines ->
                onSave(base.mapIndexed { i, c -> if (i in position..last) c.copy(translated = lines[i - position]) else c })
            }
        }) { Text(if (ar) "استبدال" else "Replace") } },
        dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
}
