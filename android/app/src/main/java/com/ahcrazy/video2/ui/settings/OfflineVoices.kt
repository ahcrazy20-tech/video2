package com.ahcrazy.video2.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.data.dubbing.SupertonicDownload
import com.ahcrazy.video2.data.dubbing.SupertonicModel
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.theme.V2

/** Download, remove and order the on-phone dubbing voices. */
@Composable
internal fun OfflineVoices(ar: Boolean) {
    val context = LocalContext.current.applicationContext
    val state by SupertonicDownload.state.collectAsState()
    var version by remember { mutableStateOf(0) }
    val ready = remember(state, version) { SupertonicModel.isReady(context) }
    val prefs = remember { context.getSharedPreferences("offline-voices", Context.MODE_PRIVATE) }
    var first by remember { mutableStateOf(prefs.getBoolean("first", false)) }
    val size = SupertonicModel.totalBytes / 1_000_000
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (ar) "٥ أصوات رجالة و٥ ستات بتشتغل على الموبايل من غير إنترنت ولا كوتا (Supertonic 3، عربي فصيح تقريباً). بتتستخدم في دبلجة Gemini لما المحركات التانية ما تقدرش."
                else "5 male and 5 female voices that run on the phone with no internet and no quota (Supertonic 3, mostly standard Arabic). Used by the Gemini dub when the other engines cannot.",
                fontSize = 11.sp, color = V2.TextDim)
            val running = state.running
            if (ready) {
                Text(if (ar) "✓ متنزّلة وجاهزة" else "✓ Downloaded and ready", fontSize = 13.sp, color = V2.Mint)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Switch(checked = first, onCheckedChange = { first = it; prefs.edit().putBoolean("first", it).apply() })
                    Text(if (ar) "استخدمها قبل أصوات Edge" else "Use them before Edge voices", fontSize = 12.sp)
                }
                TextButton(onClick = { SupertonicModel.delete(context); version++ }) { Text(if (ar) "امسحها" else "Remove") }
            } else if (running) {
                LinearProgressIndicator(progress = { state.done.toFloat() / SupertonicModel.totalBytes }, modifier = Modifier.fillMaxWidth())
                Text("${state.done / 1_000_000} / $size MB", fontSize = 12.sp, color = V2.TextDim)
                TextButton(onClick = { SupertonicDownload.cancel() }) { Text(if (ar) "إيقاف (بتكمّل من مكانها)" else "Stop (resumes later)") }
            } else {
                Button(onClick = { SupertonicDownload.start(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (ar) "نزّل الأصوات ($size ميجا)" else "Download voices ($size MB)")
                }
                state.error?.let { Text((if (ar) "ما كملش: " else "Failed: ") + it, fontSize = 12.sp, color = V2.Gold) }
            }
        }
    }
}
