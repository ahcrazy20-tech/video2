package com.ahcrazy.video2.ui.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SubtitleText
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AssistantDialog(videoId: String, cues: List<SubCue>, ar: Boolean, onDismiss: () -> Unit, onSeek: (Double) -> Unit) {
    val app = (LocalContext.current as android.app.Activity).app()
    val scope = rememberCoroutineScope()
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val language = if (ar) "Arabic" else "English"
    var study by remember { mutableStateOf(false) }
    if (study) StudyDialog(videoId, cues, ar, onDismiss = { study = false }, onSeek = onSeek)

    fun run(work: suspend ((Int, Int) -> Unit) -> String) {
        busy = true; answer = ""; status = if (ar) "بفكر…" else "Thinking…"
        scope.launch {
            try {
                answer = work { part, total -> status = if (ar) "جزء $part من $total" else "Part $part of $total" }
                status = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.message ?: if (ar) "حصل خطأ" else "Something went wrong"
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(onDismissRequest = onDismiss, containerColor = V2.Card,
        title = { Text(if (ar) "✨ المساعد الذكي" else "✨ Smart assistant") },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (ar) "تم" else "Done", color = V2.Mint) } },
        text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(if (ar) "نص الترجمة بيتبعت لمزود الذكاء الاصطناعي اللي حافظ مفتاحه." else "The subtitle text is sent to the AI provider whose key you saved.",
                fontSize = 11.sp, color = V2.TextDim)
            Button(onClick = { run { step -> app.assistant.summary(videoId, cues, language, step) } },
                enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text(if (ar) "ملخص وفصول الفيديو" else "Summary and chapters")
            }
            OutlinedTextField(question, { question = it }, Modifier.fillMaxWidth().padding(top = 10.dp),
                placeholder = { Text(if (ar) "اسأل عن الفيديو…" else "Ask about this video…") })
            Button(onClick = { val q = question.trim(); run { step -> app.assistant.ask(cues, q, language, step) } },
                enabled = !busy && question.isNotBlank(), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(if (ar) "اسأل" else "Ask")
            }
            Button(onClick = { study = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(if (ar) "وضع المذاكرة: ملاحظات وكروت أسئلة" else "Study mode: notes and quiz cards")
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp), color = V2.Accent)
            if (status.isNotEmpty()) Text(status, color = V2.Gold, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            val times = remember(answer) { SubtitleText.timestamps(answer) }
            if (times.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp)) {
                times.forEach { t -> TextButton(onClick = { onSeek(t) }) { Text("▶ " + SubtitleText.stamp(t), color = V2.Gold) } }
            }
            if (answer.isNotEmpty()) SelectionContainer { Text(answer, fontSize = 13.sp, modifier = Modifier.padding(vertical = 10.dp)) }
        }
    })
}
