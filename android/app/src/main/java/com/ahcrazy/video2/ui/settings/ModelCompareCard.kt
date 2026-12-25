package com.ahcrazy.video2.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.net.ChatClient
import com.ahcrazy.video2.core.net.ModelChain
import com.ahcrazy.video2.core.net.ModelCompare
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.launch

/**
 * Button and dialog that translate the same 30 test lines with two of the providers that have a key, side by side, with the time
 * each took: "which of my models is better at Egyptian Arabic?" answered by reading, not by guessing. Costs two text requests.
 */
@Composable
internal fun ModelCompareCard(ar: Boolean) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as Video2Application
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    val keyed = remember(open) { ChatClient.endpoints.keys.filter { app.settings.hasKey(it) } }
    var a by remember(keyed) { mutableStateOf(keyed.getOrNull(0)) }
    var b by remember(keyed) { mutableStateOf(keyed.getOrNull(1)) }
    val sides = remember { mutableStateListOf<ModelCompare.Side>() }

    OutlinedButton(onClick = { open = true; sides.clear() }, modifier = Modifier.fillMaxWidth()) {
        Text(if (ar) "قارن موديلين: نفس الـ 30 سطر" else "Compare two models: the same 30 lines")
    }
    if (open) AlertDialog(onDismissRequest = { open = false },
        title = { Text(if (ar) "مقارنة موديلين" else "Compare two models") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                if (keyed.size < 2) {
                    Text(if (ar) "محتاج مفتاحين على الأقل من مزودين مختلفين (Gemini وGroq مثلًا) عشان تقارن." else "You need keys of at least two providers to compare.",
                        fontSize = 12.sp, color = V2.TextDim)
                } else {
                    Text("A", fontSize = 12.sp, color = V2.TextDim)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        keyed.forEach { id -> TextButton(onClick = { a = id }, enabled = !running) { Text((if (a == id) "✓ " else "") + ModelChain.displayName(id), fontSize = 12.sp) } }
                    }
                    Text("B", fontSize = 12.sp, color = V2.TextDim)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        keyed.forEach { id -> TextButton(onClick = { b = id }, enabled = !running) { Text((if (b == id) "✓ " else "") + ModelChain.displayName(id), fontSize = 12.sp) } }
                    }
                    if (running) Text(if (ar) "بيترجم… (لحد دقيقتين لكل واحد)" else "Translating… (up to two minutes each)", fontSize = 11.sp, color = V2.TextDim)
                }
                if (sides.size == 2) {
                    val text = ModelCompare.report(sides[0], sides[1], ar)
                    Text(text, fontSize = 11.sp, color = V2.Text, modifier = Modifier.padding(top = 4.dp))
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    val first = a; val second = b
                    if (first != null && second != null && first != second) {
                        running = true; sides.clear()
                        scope.launch {
                            try {
                                val done = listOf(first, second).map { id -> ModelCompare.side(id, app.translations.askProvider(id, ModelCompare.SYSTEM, ModelCompare.user())) }
                                sides.addAll(done)
                            } finally { running = false }
                        }
                    }
                }, enabled = !running && keyed.size >= 2 && a != null && b != null && a != b) { Text(if (ar) "ابدأ المقارنة" else "Compare") }
                TextButton(onClick = {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, ModelCompare.report(sides[0], sides[1], ar))
                    ctx.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }, enabled = !running && sides.size == 2) { Text(if (ar) "شارك" else "Share") }
            }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(if (ar) "إغلاق" else "Close") } })
}
