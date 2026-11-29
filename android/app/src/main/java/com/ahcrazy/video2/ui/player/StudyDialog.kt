package com.ahcrazy.video2.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SubtitleText
import com.ahcrazy.video2.data.StudyPack
import com.ahcrazy.video2.data.study
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.CancellationException
import java.io.File

/** «وضع المذاكرة»: notes and question cards for the video, each with the second it comes from. */
@Composable
internal fun StudyDialog(videoId: String, cues: List<SubCue>, ar: Boolean, onDismiss: () -> Unit, onSeek: (Double) -> Unit) {
    val ctx = LocalContext.current
    val app = (ctx as android.app.Activity).app()
    var pack by remember { mutableStateOf<StudyPack?>(null) }
    var status by remember { mutableStateOf(if (ar) "بنجهّز المذاكرة…" else "Preparing your study pack…") }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(videoId, attempt) {
        failed = false
        pack = null
        status = if (ar) "بنجهّز المذاكرة…" else "Preparing your study pack…"
        try {
            pack = app.assistant.study(videoId, cues, if (ar) "Arabic" else "English", File(ctx.cacheDir, "assistant")) { part, total ->
                status = if (ar) "جزء $part من $total" else "Part $part of $total"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            status = e.message ?: if (ar) "حصل خطأ" else "Something went wrong"
        }
    }

    AlertDialog(onDismissRequest = onDismiss, containerColor = V2.Card,
        title = { Text(if (ar) "📚 وضع المذاكرة" else "📚 Study mode") },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (ar) "تم" else "Done", color = V2.Mint) } },
        dismissButton = if (failed) {{ TextButton(onClick = { attempt++ }) { Text(if (ar) "حاول تاني" else "Try again") } }} else null,
        text = {
            val ready = pack
            if (ready == null) {
                Column {
                    if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth(), color = V2.Accent)
                    Text(status, color = if (failed) V2.Gold else V2.TextDim, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                }
            } else Column(Modifier.heightIn(max = 460.dp)) {
                TabRow(selectedTabIndex = tab, containerColor = V2.Card) {
                    Tab(tab == 0, { tab = 0 }, text = { Text(if (ar) "ملاحظات (${ready.notes.size})" else "Notes (${ready.notes.size})") })
                    Tab(tab == 1, { tab = 1 }, text = { Text(if (ar) "كروت (${ready.cards.size})" else "Cards (${ready.cards.size})") })
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tab == 0) ready.notes.forEach { note ->
                        Row(verticalAlignment = Alignment.Top) {
                            if (note.timeSec != null) TextButton(onClick = { onSeek(note.timeSec) }) {
                                Text("▶ " + SubtitleText.stamp(note.timeSec), color = V2.Gold, fontSize = 12.sp)
                            }
                            Text(note.text, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(top = 10.dp))
                        }
                    } else ready.cards.forEach { card ->
                        var shown by remember(card) { mutableStateOf(false) }
                        Surface(shape = RoundedCornerShape(14.dp), color = V2.CardSoft, modifier = Modifier.fillMaxWidth().clickable { shown = !shown }) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(card.question, fontSize = 14.sp)
                                if (shown) Text(card.answer, fontSize = 13.sp, color = V2.Mint)
                                else Text(if (ar) "دوس لإظهار الإجابة" else "Tap to show the answer", fontSize = 11.sp, color = V2.TextDim)
                                if (shown && card.timeSec != null) TextButton(onClick = { onSeek(card.timeSec) }) {
                                    Text("▶ " + SubtitleText.stamp(card.timeSec), color = V2.Gold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        })
}
