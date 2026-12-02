package com.ahcrazy.video2.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.components.SectionTitle
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.Video2Appearance

@Composable
internal fun AppearancePicker(ar: Boolean, selected: Video2Appearance, onSelect: (Video2Appearance) -> Unit) {
    SectionTitle(if (ar) "المظهر" else "Appearance")
    GlassCard(Modifier.fillMaxWidth(), emphasized = true) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (ar) "ثيمات كادر" else "Kadr themes", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(if (ar) "اختار الجو اللي يريّحك: خلفيات بتتحرك بهدوء وألوان مختلفة. «كلاسيك» لون سادة، و«منتصف الليل» أسود كامل يوفّر البطارية." else
                "Pick the mood you like: softly moving backgrounds in different colours. Classic is flat, Midnight is pure black.",
                color = V2.TextDim, fontSize = 12.sp)
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Video2Appearance.entries.chunked(3).forEach { rowThemes ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowThemes.forEach { theme ->
                            val active = theme == selected
                            val shape = RoundedCornerShape(16.dp)
                            val border by animateColorAsState(if (active) Color.White else Color.White.copy(alpha = .19f), label = "theme-border")
                            val lift by animateFloatAsState(if (active) 1.04f else 1f, label = "theme-lift")
                            Column(Modifier.weight(1f).graphicsLayer { scaleX = lift; scaleY = lift }.clip(shape).background(theme.ink)
                                .border(if (active) 2.dp else 1.dp, border, shape)
                                .selectable(active, role = Role.RadioButton) { onSelect(theme) }.padding(7.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(11.dp))
                                    .background(Brush.verticalGradient(listOf(theme.swatch.copy(alpha = .75f), theme.ink))), Alignment.BottomCenter) {
                                    Box(Modifier.padding(bottom = 6.dp).fillMaxWidth(.7f).height(12.dp).clip(CircleShape)
                                        .background(Color.White.copy(alpha = .14f)), Alignment.CenterStart) {
                                        Box(Modifier.padding(start = 3.dp).width(22.dp).height(8.dp).clip(CircleShape)
                                            .background(theme.swatch))
                                    }
                                }
                                Text(if (ar) theme.ar else theme.en, color = Color.White, fontSize = 11.sp, textAlign = TextAlign.Center)
                            }
                        }
                        repeat(3 - rowThemes.size) { Box(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}
