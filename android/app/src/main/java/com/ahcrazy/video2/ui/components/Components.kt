package com.ahcrazy.video2.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.appear
import com.ahcrazy.video2.ui.theme.glassSurface

@Composable
fun GlassCard(modifier: Modifier = Modifier, emphasized: Boolean = false, content: @Composable () -> Unit) {
    Box(modifier.glassSurface(RoundedCornerShape(22.dp), emphasized).padding(15.dp)) { content() }
}

@Composable
fun SectionTitle(text: String, icon: ImageVector? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp)) {
        if (icon != null) { Icon(icon, null, tint = V2.Accent, modifier = Modifier.size(19.dp)); Spacer(Modifier.width(7.dp)) }
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, hint: String) {
    Column(Modifier.fillMaxWidth().appear().padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(104.dp).background(Brush.radialGradient(listOf(V2.Accent.copy(alpha = .26f), Color.Transparent))),
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(74.dp).glassSurface(RoundedCornerShape(24.dp), emphasized = true), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = V2.Accent, modifier = Modifier.size(34.dp))
            }
        }
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
        Text(hint, fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
fun BusyButton(text: String, busy: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = !busy, modifier = modifier) {
        if (busy) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
        else Text(text, fontSize = 13.sp)
    }
}

/**
 * Labeled option row. Tapping opens a bottom sheet with a radio-style list (check mark on the current choice),
 * and a search box when the list is long. Same signature as the old dropdown, so every picker in the app gets it.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun <T> PickerRow(label: String, current: T, options: List<T>, title: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button) { open = true }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Box(Modifier.clip(RoundedCornerShape(50)).background(V2.Gold.copy(alpha = .12f)).padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title(current), fontSize = 12.sp, color = V2.Gold, fontWeight = FontWeight.SemiBold)
                Icon(androidx.compose.material.icons.Icons.Filled.ExpandMore, null, tint = V2.Gold, modifier = Modifier.size(18.dp))
            }
        }
    }
    if (open) {
        var q by remember { mutableStateOf("") }
        val shown = if (q.isBlank()) options else options.filter { title(it).contains(q.trim(), ignoreCase = true) }
        androidx.compose.material3.ModalBottomSheet(onDismissRequest = { open = false }, containerColor = V2.Card,
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = options.size > 8)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                Text(label, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
                if (options.size > 8) androidx.compose.material3.OutlinedTextField(q, { q = it }, singleLine = true,
                    leadingIcon = { Icon(androidx.compose.material.icons.Icons.Filled.Search, null) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth()) {
                    items(shown.size) { i ->
                        val o = shown[i]
                        val active = o == current
                        val bg by androidx.compose.animation.animateColorAsState(
                            if (active) V2.Accent.copy(alpha = .16f) else Color.Transparent, label = "pick-bg")
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(14.dp)).background(bg)
                            .clickable(role = androidx.compose.ui.semantics.Role.RadioButton) {
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                onPick(o); open = false
                            }.padding(horizontal = 12.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(title(o), fontSize = 14.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.weight(1f))
                            if (active) Icon(androidx.compose.material.icons.Icons.Filled.Check, null, tint = V2.Accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChipPreview(text: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.15f)).padding(horizontal = 7.dp, vertical = 3.dp)) {
        Text(text, fontSize = 10.sp, color = color, fontWeight = FontWeight.Bold)
    }
}

fun qualityOptions(ar: Boolean): List<Pair<Int, String>> = listOf(
    0 to if (ar) "تلقائي" else "Auto", 1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p"
)
