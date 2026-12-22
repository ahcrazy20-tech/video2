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
import com.ahcrazy.video2.data.dubbing.SpeakerModel
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.theme.V2

/** Download or remove the small speaker model that tells who speaks each line, on the phone. */
@Composable
internal fun SpeakerModelCard(ar: Boolean) {
    val context = LocalContext.current.applicationContext
    val state by SpeakerModel.state.collectAsState()
    var version by remember { mutableStateOf(0) }
    val ready = remember(state, version) { SpeakerModel.isReady(context) }
    val size = SpeakerModel.SIZE / 1_000_000
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (ar) "تمييز المتكلمين على الموبايل: بيعرف مين بيتكلم في كل سطر من الصوت نفسه (رجل أو ست)، فالدبلجة ما بترفعش الصوت ولا بتصرف طلبات Gemini عشان تحلل المتكلمين. موديل WeSpeaker (CC-BY-4.0)."
                else "Speakers on the phone: finds who speaks each line from the voice itself (man or woman), so the dub neither uploads the audio nor spends Gemini requests on speaker analysis. WeSpeaker model (CC-BY-4.0).",
                fontSize = 11.sp, color = V2.TextDim)
            if (ready) {
                Text(if (ar) "✓ متنزّل وشغّال في كل دبلجة جديدة" else "✓ Downloaded and used by every new dub", fontSize = 13.sp, color = V2.Mint)
                TextButton(onClick = { SpeakerModel.delete(context); version++ }) { Text(if (ar) "امسحه" else "Remove") }
            } else if (state.running) {
                LinearProgressIndicator(progress = { state.done.toFloat() / SpeakerModel.SIZE }, modifier = Modifier.fillMaxWidth())
                Text("${state.done / 1_000_000} / $size MB", fontSize = 12.sp, color = V2.TextDim)
                TextButton(onClick = { SpeakerModel.cancel() }) { Text(if (ar) "إيقاف (بيكمّل من مكانه)" else "Stop (resumes later)") }
            } else {
                Button(onClick = { SpeakerModel.start(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (ar) "نزّل الموديل ($size ميجا)" else "Download the model ($size MB)")
                }
                state.error?.let { Text((if (ar) "ما كملش: " else "Failed: ") + it, fontSize = 12.sp, color = V2.Gold) }
            }
        }
    }
}
