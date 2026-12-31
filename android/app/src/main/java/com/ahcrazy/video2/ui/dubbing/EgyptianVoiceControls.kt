package com.ahcrazy.video2.ui.dubbing

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.data.dubbing.EgyptianTtsModel
import com.ahcrazy.video2.data.dubbing.EgyptianTtsModels
import com.ahcrazy.video2.data.dubbing.EgyptianVoiceBank
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun EgyptianVoiceControls(model: EgyptianTtsModel, ar: Boolean, enabled: Boolean, installed: Boolean,
                                    slots: List<String>, onChanged: () -> Unit) = key(model) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val models = remember { EgyptianTtsModels(context) }
    val bank = remember { EgyptianVoiceBank(context.noBackupFilesDir) }
    var signal by remember { mutableStateOf<CancellationSignal?>(null) }
    var bytes by remember { mutableStateOf(models.downloaded(model)) }
    var error by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var slot by remember { mutableStateOf<String?>(null) }
    var uri by remember { mutableStateOf<Uri?>(null) }
    var transcript by remember { mutableStateOf("") }
    var permission by remember { mutableStateOf(false) }
    var removeSlot by remember { mutableStateOf<String?>(null) }
    val compatible = remember { models.compatible() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri = it }
    DisposableEffect(Unit) { onDispose { signal?.cancel() } }

    Text(if (ar) "محرك مصري تجريبي يعمل من غير إنترنت بعد التنزيل. يلزم صوت مرجعي مصرح به، مش صوت الفيديو الأصلي."
        else "Experimental Egyptian speech, offline after download. Requires an authorised reference voice, not the source video's voice.",
        style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
    if (!compatible) Text(if (ar) "المحرك يحتاج ARM64 وذاكرة فعلية 8 GiB على الأقل."
        else "Requires ARM64 and at least 8 GiB physical RAM.", color = V2.Gold, style = MaterialTheme.typography.bodySmall)
    if (!installed) {
        if (signal != null) {
            LinearProgressIndicator(progress = { (bytes.toFloat() / model.bytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text("${bytes / 1_000_000} / ${model.bytes / 1_000_000} MB")
            TextButton(onClick = { signal?.cancel() }) { Text(if (ar) "إيقاف التنزيل" else "Stop download") }
        } else Button(onClick = {
            val cancellation = CancellationSignal()
            signal = cancellation; error = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { models.download(model, cancellation) { n -> scope.launch { bytes = n } } }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { if (!cancellation.isCanceled) error = e.message ?: e.javaClass.simpleName }
                finally { signal = null; bytes = models.downloaded(model); onChanged() }
            }
        }, enabled = enabled && compatible, modifier = Modifier.fillMaxWidth().testTag("dubbing.egyptian.download")) {
            Text(if (ar) "نزّل ${model.label} (${model.bytes / 1_000_000} MB)" else "Download ${model.label} (${model.bytes / 1_000_000} MB)")
        }
    } else Text(if (ar) "ملفات الموديل جاهزة · جرّب المعاينة" else "Weights installed · test with Preview", color = V2.Mint)
    error?.let { Text(it, color = V2.Danger, style = MaterialTheme.typography.bodySmall) }
    Text(if (ar) "الأصوات المرجعية (${slots.size}/10)" else "Reference voices (${slots.size}/10)", style = MaterialTheme.typography.titleMedium)
    Text(if (ar) "استورد WAV أحادي 16-bit مدته 1–5 ثوانٍ، واكتب الكلام المنطوق بالضبط. الملفات محفوظة محليًا."
        else "Import a 1–5 second mono PCM16 WAV and enter its exact transcript. References stay on-device.",
        style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
    EgyptianVoiceBank.IDS.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            pair.forEach { id ->
                TextButton(enabled = enabled && !importing && signal == null, onClick = {
                    slot = id; uri = null; transcript = ""; permission = false; error = null
                }) { Text(if (id in slots) "$id ✓" else "$id +") }
            }
        }
    }
    slot?.let { id ->
        AlertDialog(onDismissRequest = { if (!importing) slot = null },
            title = { Text(if (ar) "الصوت المرجعي $id" else "Reference $id") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !importing, onClick = { picker.launch(arrayOf("audio/wav", "audio/x-wav", "audio/*")) }) {
                        Text(if (uri == null) (if (ar) "اختار ملف WAV" else "Choose WAV") else (if (ar) "تم اختيار الملف" else "File selected"))
                    }
                    OutlinedTextField(transcript, { if (it.length <= 1000) transcript = it }, enabled = !importing,
                        label = { Text(if (ar) "النص المنطوق في العينة" else "Exact reference transcript") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(permission, { permission = it }, enabled = !importing)
                        Text(if (ar) "الصوت لي أو عندي إذن واضح باستخدامه لتوليد الكلام." else "This voice is mine or I have explicit permission to synthesize speech with it.")
                    }
                    if (id in slots) TextButton(enabled = !importing, onClick = { slot = null; removeSlot = id }) {
                        Text(if (ar) "احذف المرجع الحالي" else "Remove current reference")
                    }
                    error?.let { Text(it, color = V2.Danger) }
                }
            }, confirmButton = {
                TextButton(enabled = uri != null && transcript.isNotBlank() && permission && !importing, onClick = {
                    val selected = uri ?: return@TextButton
                    val words = transcript
                    importing = true; error = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                requireNotNull(context.contentResolver.openInputStream(selected)).use { bank.importVoice(id, it, words, true) }
                            }
                            slot = null; onChanged()
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "Invalid reference" }
                        finally { importing = false }
                    }
                }) { Text(if (ar) "احفظ المرجع" else "Save reference") }
            }, dismissButton = { TextButton(enabled = !importing, onClick = { slot = null }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
    removeSlot?.let { id ->
        AlertDialog(onDismissRequest = { removeSlot = null },
            title = { Text(if (ar) "حذف المرجع $id؟" else "Remove reference $id?") },
            text = { Text(if (ar) "مش هيتم حذف أي دبلجة محفوظة." else "Existing dubbed tracks will not be deleted.") },
            confirmButton = { TextButton(onClick = {
                removeSlot = null
                if (!bank.remove(id)) error = if (ar) "تعذر حذف المرجع" else "Could not remove reference"
                onChanged()
            }) { Text(if (ar) "حذف" else "Remove") } },
            dismissButton = { TextButton(onClick = { removeSlot = null }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
}
