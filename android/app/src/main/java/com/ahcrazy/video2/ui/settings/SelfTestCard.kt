package com.ahcrazy.video2.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.ahcrazy.video2.data.CheckResult
import com.ahcrazy.video2.data.CheckStatus
import com.ahcrazy.video2.data.SelfTest
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.launch

/** Button and report dialog of the self-test ("does it all work on this phone?"). */
@Composable
internal fun SelfTestCard(ar: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    val results = remember { mutableStateListOf<CheckResult>() }
    OutlinedButton(onClick = {
        open = true; running = true; results.clear()
        scope.launch { try { SelfTest.run(ctx) { results.add(it) } } finally { running = false } }
    }, modifier = Modifier.fillMaxWidth()) { Text(if (ar) "فحص ذاتي: إيه شغال على موبايلي؟" else "Self-test: what works on my phone?") }
    if (open) AlertDialog(onDismissRequest = { open = false },
        title = { Text(if (ar) "نتيجة الفحص" else "Self-test report") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                results.forEach { r ->
                    val color = when (r.status) { CheckStatus.OK -> V2.Gold; CheckStatus.WARN -> V2.TextDim; CheckStatus.FAIL -> V2.Danger }
                    val mark = when (r.status) { CheckStatus.OK -> "✓"; CheckStatus.WARN -> "!"; CheckStatus.FAIL -> "✗" }
                    Column {
                        Text("$mark ${if (ar) r.labelAr else r.labelEn}", color = color, fontSize = 13.sp)
                        Text(if (ar) r.detailAr else r.detailEn, fontSize = 11.sp, color = V2.TextDim, modifier = Modifier.padding(start = 12.dp))
                    }
                }
                if (running) Text(if (ar) "بيفحص…" else "Checking…", fontSize = 11.sp, color = V2.TextDim)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_TEXT, SelfTest.report(results.toList(), ar))
                ctx.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }, enabled = !running) { Text(if (ar) "شارك التقرير" else "Share report") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(if (ar) "إغلاق" else "Close") } })
}
