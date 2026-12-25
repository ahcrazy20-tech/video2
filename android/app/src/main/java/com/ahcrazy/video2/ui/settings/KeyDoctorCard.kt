package com.ahcrazy.video2.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.data.KeyDoctor
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the daily key check found: how many keys work, which ones a provider rejects and which Gemini keys share one Google project
 * (and so one quota). The button checks again now; the check reads each provider's model list and spends none of the free quota.
 */
@Composable
internal fun KeyDoctorCard(ar: Boolean) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as Video2Application
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<KeyDoctor.Report?>(null) }
    var running by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { report = withContext(Dispatchers.IO) { KeyDoctor.lastReport(ctx) } }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = {
            running = true
            scope.launch {
                try { report = withContext(Dispatchers.IO) { KeyDoctor.runNow(ctx, app.settings) } } finally { running = false }
            }
        }, enabled = !running, modifier = Modifier.fillMaxWidth()) {
            Text(if (running) (if (ar) "بيفحص المفاتيح…" else "Checking keys…") else (if (ar) "افحص كل المفاتيح دلوقتي" else "Check all keys now"))
        }
        val r = report
        if (r == null) {
            Text(if (ar) "التطبيق بيفحص المفاتيح لوحده مرة كل يوم (من غير ما يصرف من الكوتة)." else "The app checks the keys by itself once a day (without spending quota).",
                fontSize = 11.sp, color = V2.TextDim)
        } else {
            val ago = ((System.currentTimeMillis() - r.at) / 60_000L).coerceAtLeast(0)
            val whenText = if (ar) (if (ago < 90) "من $ago دقيقة" else "من ${ago / 60} ساعة") else (if (ago < 90) "$ago min ago" else "${ago / 60} h ago")
            Text((if (ar) "آخر فحص $whenText: " else "Last check $whenText: ") + KeyDoctor.summaryLine(r, ar), fontSize = 11.sp, color = V2.Text)
            KeyDoctor.findings(r).forEach { Text(KeyDoctor.describe(it, ar), fontSize = 11.sp, color = V2.Gold) }
        }
    }
}
