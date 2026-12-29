package com.ahcrazy.video2.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.core.net.UsageLedgers
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun TaskUsage(stage: UsageStage, ar: Boolean) {
    val ledger = UsageLedgers.shared ?: return
    val usage by produceState("", stage, ledger, ar) {
        value = ""
        while (true) {
            value = withContext(Dispatchers.Default) {
                val used = ledger.stageTotal(stage)
                val cap = ledger.stageLimit(stage)
                val count = if (cap > 0) "$used / $cap" else "$used"
                if (ar) "Gemini · ${stage.ar} · إجمالي اليوم لكل المهام $count طلب"
                else "Gemini · ${stage.en} · all tasks today $count requests"
            }
            delay(5000)
        }
    }
    if (usage.isNotEmpty()) Text(usage, fontSize = 11.sp, color = V2.TextDim)
}
