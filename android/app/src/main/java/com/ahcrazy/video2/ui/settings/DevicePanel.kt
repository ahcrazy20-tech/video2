package com.ahcrazy.video2.ui.settings

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ahcrazy.video2.data.DeviceSession
import com.ahcrazy.video2.ui.theme.V2

@Composable internal fun DevicePanel(ar: Boolean) {
    val context = LocalContext.current
    val summary by DeviceSession.state.collectAsStateWithLifecycle()
    Text(if (ar) "قياس الأداء على جهازك" else "Device performance", color = V2.Mint)
    Text(if (ar) "عيّنة كل ٥ ثوانٍ لمدة ١٥ دقيقة. استخدم كادر وارجع هنا للنتيجة. البطارية تخص الجهاز كله، و١٠٠٪ معالج تعادل نواة واحدة."
        else "Samples every 5 seconds for 15 minutes. Use Kadr and return here. Battery is device-wide. 100% CPU equals one core.",
        fontSize = 11.sp, color = V2.TextDim)
    summary.latest?.let { r ->
        val clock = com.ahcrazy.video2.data.taskTime(r.seconds)
        Text("$clock · CPU ${r.cpu}% · PSS ${r.pssMb} MiB", fontSize = 13.sp)
        Text((if (ar) "أعلى ذاكرة" else "Peak memory") + " ${summary.peakMb} MiB · " +
            (if (ar) "البطارية" else "Battery") + " ${summary.firstBattery ?: "—"}% → ${r.battery ?: "—"}% · ${r.temp ?: "—"} °C", fontSize = 12.sp)
        r.thermal?.let { level ->
            Text((if (ar) "الضغط الحراري للنظام" else "System thermal status") + " $level/6",
                color = if (level >= 3) V2.Gold else V2.TextDim, fontSize = 12.sp)
        }
    }
    if (summary.error) Text(if (ar) "تعذر قراءة مؤشرات الجهاز" else "Device metrics unavailable", color = V2.Gold)
    OutlinedButton(onClick = { if (summary.running) DeviceSession.stop() else DeviceSession.start(context) }) {
        Text(if (summary.running) { if (ar) "إيقاف القياس" else "Stop measurement" }
            else if (ar) "ابدأ القياس" else "Start measurement")
    }
}
