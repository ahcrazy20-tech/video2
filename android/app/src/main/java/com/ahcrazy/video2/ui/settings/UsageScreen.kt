package com.ahcrazy.video2.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.core.net.UsageLedger
import com.ahcrazy.video2.core.net.UsageStage
import com.ahcrazy.video2.core.net.usageKey
import kotlinx.coroutines.withContext
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.glassSurface
import com.ahcrazy.video2.ui.theme.pressScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun keyName(slot: String, ar: Boolean): String {
    val n = if (slot == "gemini") 1 else slot.removePrefix("gemini").toIntOrNull() ?: 0
    return if (n > 0) (if (ar) "مفتاح $n" else "Key $n") else slot
}

@Composable
internal fun UsageEntry(ar: Boolean, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).pressScale().glassSurface(RoundedCornerShape(19.dp))
        .clickable(role = Role.Button, onClick = onOpen).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Outlined.BarChart, null, tint = V2.Accent)
        Column(Modifier.weight(1f)) {
            Text(if (ar) "الاستهلاك والحدود" else "Usage & limits", style = MaterialTheme.typography.titleMedium)
            Text(if (ar) "طلبات جمناي النهاردة لكل مرحلة ومفتاح وموديل، وحدود تحددها" else "Today's Gemini requests per stage, key and model, with limits you set",
                color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
        }
        Icon(if (ar) Icons.Filled.ChevronLeft else Icons.Filled.ChevronRight, null, tint = V2.TextDim)
    }
}

/** Today's Gemini requests by stage, key and model, the user's limits, and the key+model pairs that are out of quota. */
@Composable
internal fun UsageScreen(ar: Boolean, ledger: UsageLedger?, probe: (suspend () -> List<String>)? = null, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(2_000); tick++ } }
    val rows = remember(tick) { ledger?.rows().orEmpty() }
    val parked = remember(tick) { ledger?.parkedPairs().orEmpty() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(if (ar) "رجوع" else "Back") }
            Text(if (ar) "الاستهلاك والحدود" else "Usage & limits", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text(if (ar) "العدّاد بيتصفّر مع تجديد حصة جوجل (12 بالليل بتوقيت المحيط الهادي). 0 في الحد يعني من غير حد. لما مرحلة توصل لحدها بتقف جمناي فيها وبتكمل بمزود تاني لو متاح."
            else "Counters reset with Google's quota (midnight Pacific). 0 means no limit. When a stage reaches its limit, Gemini stops for it and another provider is used if available.",
            fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.padding(vertical = 8.dp))
        if (ledger == null) { Text(if (ar) "العدّاد مش متاح." else "Counters unavailable."); return@Column }
        if (probe != null) {
            var report by remember { mutableStateOf<List<String>?>(null) }
            var running by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (ar) "فحص المفاتيح والموديلات" else "Check keys and models", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(if (ar) "بيسأل جوجل هل كل موديل موجود وهل كل مفتاح شغال، وبعدين بيجرّب كل موديل نص بترجمة 3 سطور بالعربي (طلب صغير لكل موديل على مفتاح واحد) ويقولك مين بيرد ومين وقع. الموديل اللي وقع بيتأخّر لآخر الطابور كام ساعة."
                        else "Asks Google whether each model exists and each key works, then sends every text model a real three-line Arabic translation (one small request per model, on one key) and says which answer and which fail. A model that fails goes to the end of the line for a few hours.",
                        fontSize = 12.sp, color = V2.TextDim)
                    OutlinedButton(onClick = {
                        running = true
                        scope.launch { report = runCatching { probe() }.getOrElse { listOf("فشل الفحص: ${it.message}") }; running = false }
                    }, enabled = !running) { Text(if (running) (if (ar) "بيفحص…" else "Checking…") else (if (ar) "افحص دلوقتي" else "Check now")) }
                    report?.forEach { Text(it, fontSize = 12.sp) }
                }
            }
        }
        // Rough capacity of today's voice quota: every Google project gives about 10 requests per speech model per day.
        val projects by produceState(0, tick > 0) {
            value = withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val settings = (ctx.applicationContext as com.ahcrazy.video2.Video2Application).settings
                    com.ahcrazy.video2.data.AppSettings.geminiSlots.filter { settings.hasKey(it) }
                        .map { slot -> ledger.peers(usageKey(slot)).minOrNull() ?: slot }.distinct().size
                }.getOrDefault(0)
            }
        }
        if (projects > 0) {
            val speechModels = 4
            val capacity = projects * speechModels * com.ahcrazy.video2.core.dubbing.GEMINI_REQUESTS_PER_LANE_PER_DAY
            val used = rows.filter { it.stage == UsageStage.TTS }.sumOf { it.ok }
            GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (ar) "طاقة الصوت النهاردة" else "Today's voice capacity", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(if (ar) "$projects مشروع × $speechModels موديل صوت × 10 طلبات = حوالي $capacity طلب. اتسخدم $used، فاضل حوالي ${(capacity - used).coerceAtLeast(0)} (الطلب الواحد لحد 12 سطر)."
                        else "$projects projects × $speechModels speech models × 10 requests ≈ $capacity requests. Used $used, about ${(capacity - used).coerceAtLeast(0)} left (one request carries up to 12 lines).",
                        fontSize = 12.sp, color = V2.TextDim)
                    // Rough forecast: a request carries up to 12 lines of about 3 seconds each (0.6 min of dub per request).
                    val leftMin = ((capacity - used).coerceAtLeast(0) * 0.6).toInt()
                    val dayMin = (capacity * 0.6).toInt()
                    Text(if (ar) "توقّع تقريبي: تقدر تدبلج حوالي $leftMin دقيقة كمان النهارده، وحوالي $dayMin دقيقة في اليوم الكامل (بعد تجديد الكوتا منتصف الليل بتوقيت المحيط الهادي)."
                        else "Rough forecast: about $leftMin more minutes of dub today and about $dayMin minutes on a full day (quota resets at midnight Pacific).",
                        fontSize = 12.sp, color = V2.TextDim)
                }
            }
        }
        UsageStage.entries.forEach { stage ->
            val mine = rows.filter { it.stage == stage }
            val total = mine.sumOf { it.requests }
            GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (ar) stage.ar else stage.en, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        val wasted = mine.sumOf { it.limited + it.error }
                        Text((if (ar) "$total طلب النهاردة" else "$total requests today") +
                            (if (wasted > 0) (if (ar) " · ضاع $wasted" else " · $wasted wasted") else ""), color = V2.Accent, fontSize = 13.sp)
                    }
                    ledger.stageLimit(stage).takeIf { it > 0 }?.let { limit ->
                        Text(if (ar) "باقي ${(limit - total).coerceAtLeast(0)} طلب النهاردة من $limit" else "${(limit - total).coerceAtLeast(0)} of $limit requests left today",
                            fontSize = 12.sp, color = V2.Mint)
                    }
                    LimitField(if (ar) "حد المرحلة اليومي (كل المفاتيح)" else "Stage daily limit (all keys)", ledger.stageLimit(stage)) { ledger.setStageLimit(stage, it) }
                    LimitField(if (ar) "حد كل مفتاح على كل موديل" else "Limit per key and model", ledger.laneLimit(stage)) { ledger.setLaneLimit(stage, it) }
                    if (mine.isEmpty()) Text(if (ar) "مفيش طلبات لسه." else "No requests yet.", fontSize = 12.sp, color = V2.TextDim)
                    mine.forEach { r ->
                      Column {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${keyName(r.key, ar)} · ${r.model}", fontSize = 12.sp, modifier = Modifier.weight(1f))
                            val extra = buildString {
                                if (r.limited > 0) append(if (ar) " · حد ${r.limited}" else " · limit ${r.limited}")
                                if (r.error > 0) append(if (ar) " · خطأ ${r.error}" else " · err ${r.error}")
                            }
                            Text("${r.requests}$extra", fontSize = 12.sp, color = V2.TextDim)
                        }
                        ledger.lastError(stage, r.key, r.model)?.takeIf { r.error + r.limited > 0 }?.let {
                            Text((if (ar) "آخر خطأ: " else "Last error: ") + it, fontSize = 11.sp, color = V2.TextDim)
                        }
                      }
                    }
                }
            }
        }
        GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (ar) "موديلات خلصت حصتها النهاردة" else "Models out of quota today", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                if (parked.isEmpty()) Text(if (ar) "ولا واحد." else "None.", fontSize = 12.sp, color = V2.TextDim)
                val hours = { until: Long -> ((until - System.currentTimeMillis()) / 3_600_000L).coerceAtLeast(0) }
                parked.forEach { (key, model, until) ->
                    Text("${keyName(key, ar)} · $model · " + (if (ar) "يرجع بعد ${hours(until)} ساعة" else "back in ${hours(until)} h") +
                        ledger.parkedReason(key, model).takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty(), fontSize = 12.sp)
                }
                OutlinedButton(onClick = {
                    ledger.clearToday()
                    com.ahcrazy.video2.data.dubbing.GeminiKeyPool.forgetAppState()
                    listOf("gemini-translate-key-health", "gemini-key-health").forEach { ctx.getSharedPreferences(it, android.content.Context.MODE_PRIVATE).edit().clear().apply() }
                    tick++
                }, modifier = Modifier.padding(top = 6.dp)) {
                    Text(if (ar) "تصفير العدّاد وفتح كل الموديلات" else "Reset counters and unpark all")
                }
            }
        }
        val days = remember(tick) { ledger.dailyTotals().takeLast(8) }
        GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (ar) "الاستهلاك آخر الأيام (كل المراحل)" else "Requests per day", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                val peak = days.maxOfOrNull { it.second }?.coerceAtLeast(1) ?: 1
                days.forEach { (d, n) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(d.takeLast(5), fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.width(44.dp))
                        Box(Modifier.height(8.dp).fillMaxWidth(n.toFloat() / peak * 0.7f).background(V2.Accent, RoundedCornerShape(4.dp)))
                        Text("$n", fontSize = 12.sp)
                    }
                }
            }
        }
        val errors = remember(tick) { ledger.errorLog().take(20) }
        GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (ar) "سجل الأخطاء" else "Error log", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                if (errors.isEmpty()) Text(if (ar) "مفيش أخطاء النهاردة." else "No errors today.", fontSize = 12.sp, color = V2.TextDim)
                val lines = errors.map { e ->
                    val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(e[0].toLongOrNull() ?: 0L))
                    val stage = UsageStage.entries.firstOrNull { it.name == e[1] }?.let { if (ar) it.ar else it.en } ?: e[1]
                    "$time · $stage · ${keyName(e[2], ar)} · ${e[3]} · ${e[4]}"
                }
                lines.forEach { Text(it, fontSize = 11.sp, color = V2.TextDim) }
                if (lines.isNotEmpty()) OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("errors", lines.joinToString("\n")))
                }, modifier = Modifier.padding(top = 6.dp)) { Text(if (ar) "انسخ السجل" else "Copy log") }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun LimitField(label: String, value: Int, onSave: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(if (value == 0) "" else value.toString()) }
    OutlinedTextField(text, { t -> val d = t.filter(Char::isDigit).take(6); text = d; onSave(d.toIntOrNull() ?: 0) },
        label = { Text(label, fontSize = 12.sp) }, placeholder = { Text("0") }, singleLine = true,
        supportingText = { Text(if (value == 0) "0 = بدون حد" else "$value", fontSize = 11.sp) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
}
