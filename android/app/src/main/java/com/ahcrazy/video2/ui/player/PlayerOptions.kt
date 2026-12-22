package com.ahcrazy.video2.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.CaptionBackground
import com.ahcrazy.video2.core.util.CaptionColor
import com.ahcrazy.video2.core.util.CaptionPosition
import com.ahcrazy.video2.core.util.CaptionStyle
import com.ahcrazy.video2.core.util.CaptionTemplate
import com.ahcrazy.video2.core.util.MagicDuration
import com.ahcrazy.video2.core.util.SubtitleOffset
import com.ahcrazy.video2.ui.theme.V2

internal enum class SubMode(val ar: String, val en: String) {
    OFF("إيقاف", "Off"), ORIGINAL("الأصلي", "Original"), TRANSLATED("المترجم", "Translated"), BILINGUAL("ثنائي", "Bilingual")
}

internal data class PlayerTool(val icon: ImageVector, val title: String, val detail: String? = null,
                               val enabled: Boolean = true, val action: () -> Unit)

@Composable
internal fun PlayerTools(ar: Boolean, tools: List<PlayerTool>, dismiss: () -> Unit) {
    PlayerDialog(ar, if (ar) "أدوات المشغّل" else "Player tools", dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (tool in tools) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(V2.CardSoft)
                    .clickable(enabled = tool.enabled, role = Role.Button, onClick = tool.action)
                    .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val tint = if (tool.enabled) V2.Text else V2.TextDim.copy(alpha = .6f)
                    Icon(tool.icon, null, Modifier.size(20.dp), tint = if (tool.enabled) V2.Mint else tint)
                    Column(Modifier.weight(1f)) {
                        Text(tool.title, color = tint, style = MaterialTheme.typography.bodyMedium)
                        tool.detail?.let { Text(it, color = V2.TextDim, style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> PlayerChoices(ar: Boolean, title: String, options: List<T>, selected: T?, label: (T) -> String,
                               dismiss: () -> Unit, onChoose: (T) -> Unit) {
    PlayerDialog(ar, title, dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) { ChoiceList(options, selected, label, onChoose) }
    }
}

@Composable
internal fun PlayerCaptionsSettings(ar: Boolean, modes: List<SubMode>, mode: SubMode, size: Int,
                                    onMode: (SubMode) -> Unit, onSize: (Int) -> Unit, dismiss: () -> Unit,
                                    style: CaptionStyle, onStyle: (CaptionStyle) -> Unit,
                                    offsetMs: Long, onOffset: (Long) -> Unit,
                                    onAutoSync: (() -> Unit)? = null, syncBusy: Boolean = false) {
    PlayerDialog(ar, if (ar) "الترجمة على الشاشة" else "On-screen captions", dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ChoiceList(modes, mode, { if (ar) it.ar else it.en }, onMode)
            Spacer(Modifier.height(12.dp))
            Text(if (ar) "حجم الخط" else "Text size", style = MaterialTheme.typography.titleSmall)
            ChoiceList(listOf(14, 18, 23, 28), size, { "$it" }, onSize)
            Spacer(Modifier.height(12.dp))
            Text(if (ar) "توقيت الترجمة لهذا الفيديو" else "Timing for this video", style = MaterialTheme.typography.titleSmall)
            Text(SubtitleOffset.label(offsetMs, ar), color = V2.Mint, style = MaterialTheme.typography.bodyMedium)
            // "Earlier" is always the left pair, matching the left-to-right timeline.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf(-1_000L to "−1", -250L to "−¼", 250L to "+¼", 1_000L to "+1").forEach { (step, label) ->
                        val description = SubtitleOffset.label(step, ar)
                        TextButton(onClick = { onOffset(SubtitleOffset.clamp(offsetMs + step)) },
                            modifier = Modifier.semantics { contentDescription = description }) { Text(label, color = V2.Text) }
                    }
                }
            }
            if (onAutoSync != null) TextButton(onClick = onAutoSync, enabled = !syncBusy) {
                Text(if (syncBusy) (if (ar) "بحلل الصوت…" else "Analysing…") else (if (ar) "ظبّط التوقيت تلقائياً من الصوت" else "Auto-sync timing from the sound"), color = V2.Mint)
            }
            if (offsetMs != 0L) TextButton(onClick = { onOffset(0L) }) { Text(if (ar) "رجّع التوقيت الأصلي" else "Reset timing", color = V2.Mint) }
            Text(if (ar) "− لو الترجمة متأخرة عن الكلام، + لو سابقاه." else "− if subtitles lag behind speech, + if they run ahead.",
                color = V2.TextDim, style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(12.dp))
            Text(if (ar) "قوالب جاهزة" else "Ready-made looks", style = MaterialTheme.typography.titleSmall)
            CaptionTemplate.entries.forEach { t ->
                TextButton(onClick = { onSize(t.size); onStyle(t.style) }) {
                    Text(if (ar) t.ar else t.en, color = if (t.size == size && t.style == style) V2.Mint else V2.Text)
                }
            }
            Text(if (ar) "لون الترجمة" else "Translation colour", style = MaterialTheme.typography.titleSmall)
            ChoiceList(CaptionColor.entries, style.color, { if (ar) it.ar else it.en }) { onStyle(style.copy(color = it)) }
            Text(if (ar) "خلفية السطر" else "Line background", style = MaterialTheme.typography.titleSmall)
            ChoiceList(CaptionBackground.entries, style.background, { if (ar) it.ar else it.en }) { onStyle(style.copy(background = it)) }
            Text(if (ar) "مكان الترجمة" else "Position", style = MaterialTheme.typography.titleSmall)
            ChoiceList(CaptionPosition.entries, style.position, { if (ar) it.ar else it.en }) { onStyle(style.copy(position = it)) }
        }
    }
}

@Composable
internal fun PlayerCaptionSearch(ar: Boolean, cues: List<SubCue>, dismiss: () -> Unit, onJump: (SubCue) -> Unit) {
    var query by remember { mutableStateOf("") }
    val hits = remember(cues, query) {
        val q = query.trim()
        cues.asSequence().filter { q.isEmpty() || it.original.contains(q, true) || it.translated.contains(q, true) }.take(60).toList()
    }
    PlayerDialog(ar, if (ar) "بحث في الترجمة" else "Search captions", dismiss) {
        Column {
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(if (ar) "اكتب كلمة" else "Find a word") })
            Spacer(Modifier.height(8.dp))
            if (hits.isEmpty()) Text(if (ar) "مفيش نتائج" else "No matches", color = V2.TextDim)
            else LazyColumn(Modifier.heightIn(max = 350.dp)) {
                items(hits) { cue ->
                    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { onJump(cue) }.padding(vertical = 8.dp)) {
                        Text(MagicDuration.format(cue.startSec), color = V2.Mint, style = MaterialTheme.typography.labelMedium)
                        if (cue.original.isNotBlank()) Text(cue.original, style = MaterialTheme.typography.bodyMedium)
                        if (cue.translated.isNotBlank()) Text(cue.translated, color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider(color = V2.Divider)
                }
            }
        }
    }
}

@Composable
internal fun PlayerCaptionLines(original: String?, translated: String?, size: Int, style: CaptionStyle = CaptionStyle(),
                                originalLit: Int = -1, translatedLit: Int = -1, tint: Color? = null) {
    if (original == null && translated == null) return
    Column(Modifier.widthIn(max = 700.dp).padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        original?.let { PlayerCaptionLine(it, size, tint ?: Color.White, style.background, originalLit) }
        translated?.let { PlayerCaptionLine(it, size, tint ?: Color(style.color.argb), style.background, translatedLit) }
    }
}

@Composable
private fun PlayerCaptionLine(text: String, size: Int, color: Color, background: CaptionBackground, lit: Int = -1) {
    // Without a box, a soft shadow keeps the text readable over bright pictures.
    val shadow = Shadow(Color.Black, Offset(0f, 2f), blurRadius = 6f).takeIf { background != CaptionBackground.SOLID }
    // With word highlighting the words reached so far are bright and the rest dimmer (an estimate, see Karaoke).
    val shown: androidx.compose.ui.text.AnnotatedString = if (lit < 0) androidx.compose.ui.text.AnnotatedString(text) else {
        val words = text.split(' ').filter { it.isNotEmpty() }
        androidx.compose.ui.text.buildAnnotatedString {
            words.forEachIndexed { i, w ->
                if (i > 0) append(' ')
                pushStyle(androidx.compose.ui.text.SpanStyle(color = if (i < lit) color else color.copy(alpha = 0.45f)))
                append(w)
                pop()
            }
        }
    }
    Text(shown, Modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = background.alpha))
        .padding(horizontal = 10.dp, vertical = 3.dp), color = color, fontSize = size.sp, lineHeight = (size + 4).sp,
        maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = TextStyle(shadow = shadow))
}

@Composable
private fun <T> ChoiceList(options: List<T>, selected: T?, label: (T) -> String, onChoose: (T) -> Unit) {
    Column(Modifier.selectableGroup()) {
        options.forEach { option ->
            val checked = option == selected
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .selectable(selected = checked, role = Role.RadioButton, onClick = { onChoose(option) }),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = checked, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = V2.Mint))
                Text(label(option), color = if (checked) V2.Mint else V2.Text)
            }
        }
    }
}

@Composable
private fun PlayerDialog(ar: Boolean, title: String, dismiss: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = content, containerColor = V2.Card,
        confirmButton = { TextButton(onClick = dismiss) { Text(if (ar) "تم" else "Done", color = V2.Mint) } })
}

/** Three sliders for a dubbed video: the dub, the original sound under it, and the separated music (when it is on). */
@Composable
internal fun PlayerMixer(ar: Boolean, dubGain: Float, onDub: (Float) -> Unit, underPercent: Int, onUnder: (Int) -> Unit,
                         musicGain: Float?, onMusic: (Float) -> Unit, dismiss: () -> Unit) {
    PlayerDialog(ar, if (ar) "مازج الصوت" else "Sound mixer", dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text((if (ar) "صوت الدبلجة: " else "Dub voice: ") + "${(dubGain * 100).toInt()}%", style = MaterialTheme.typography.titleSmall)
            androidx.compose.material3.Slider(dubGain, onDub, valueRange = 0.2f..1f)
            Text((if (ar) "الصوت الأصلي تحت الدبلجة: " else "Original under the dub: ") + "$underPercent%", style = MaterialTheme.typography.titleSmall)
            androidx.compose.material3.Slider(underPercent.toFloat(), { onUnder(it.toInt()) }, valueRange = 0f..60f)
            if (musicGain != null) {
                Text((if (ar) "الموسيقى والمؤثرات: " else "Music and effects: ") + "${(musicGain * 100).toInt()}%", style = MaterialTheme.typography.titleSmall)
                androidx.compose.material3.Slider(musicGain, onMusic, valueRange = 0f..1f)
            }
            Text(if (ar) "الأرقام بتتحفظ للتشغيل الجاي." else "Levels are remembered for next time.", color = V2.TextDim, style = MaterialTheme.typography.labelSmall)
        }
    }
}
