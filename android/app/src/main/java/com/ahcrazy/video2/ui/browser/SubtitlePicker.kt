package com.ahcrazy.video2.ui.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ahcrazy.video2.core.util.SubtitleTracks
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.data.SubtitleCatalog
import com.ahcrazy.video2.ui.theme.V2

/** The subtitle tracks found on [page], each with a tick: the ticked ones are saved with the video and used for dubbing. */
@Composable
internal fun SubtitlePicker(ar: Boolean, page: String, modifier: Modifier = Modifier, onRescan: (() -> Unit)? = null) {
    val tracks = SubtitleCatalog.tracks(page)
    val selected = SubtitleCatalog.selected(page)
    var link by remember { mutableStateOf("") }
    var bad by remember { mutableStateOf(false) }
    Surface(modifier.fillMaxWidth().testTag("subtitles.picker"), shape = RoundedCornerShape(14.dp), color = V2.CardSoft) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (ar) "الترجمات (${tracks.size})" else "Subtitles (${tracks.size})", style = MaterialTheme.typography.titleSmall)
            if (tracks.isEmpty()) Text(
                if (ar) "مفيش ترجمات اتلقطت من الصفحة دي لسه. شغّل الفيديو وافتح قايمة الترجمة بتاعت المشغّل (CC) وغيّر اللغة، وبعدين ارجع هنا. لو الموقع مبيعرضش ملفات ترجمة (زي يوتيوب) هتلاقي الترجمة مش هتتلقط، تقدر تلصق رابط ملف .vtt أو .srt أو .ttml بنفسك تحت."
                else "No subtitles captured on this page yet. Play the video, open the player's CC menu and switch language, then come back. Sites that do not expose subtitle files (such as YouTube) cannot be captured; you can paste a .vtt, .srt or .ttml link below.",
                color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
            Text(if (ar) "اللي عليه علامة هيتحمّل مع الفيديو وتتربط بيه، وتتستخدم في الدبلجة بدل التفريغ والترجمة."
                else "Ticked ones are saved with the video, linked to it and used for dubbing instead of transcribing and translating.",
                color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
            tracks.forEachIndexed { i, track ->
                val on = track.url in selected
                Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { SubtitleCatalog.toggle(page, track.url) }
                    .testTag("subtitles.track.$i"), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = on, onCheckedChange = null)
                    Text(track.title(ar), Modifier.padding(start = 8.dp).weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.format.uppercase(), color = V2.TextDim, style = MaterialTheme.typography.labelSmall)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(link, { link = it; bad = false }, Modifier.weight(1f).testTag("subtitles.link"), singleLine = true, isError = bad,
                    placeholder = { Text(if (ar) "لصق رابط ترجمة (.vtt / .srt / .ttml)" else "Paste a subtitle link (.vtt / .srt / .ttml)") })
                FilledTonalButton(onClick = {
                    val t = SubtitleTracks.fromManual(link)
                    if (t == null) bad = true else { SubtitleCatalog.add(page, t); SubtitleCatalog.toggleOn(page, t.url); link = "" }
                }, enabled = link.isNotBlank(), modifier = Modifier.testTag("subtitles.add")) { Text(if (ar) "إضافة" else "Add") }
            }
            if (onRescan != null) TextButton(onClick = onRescan) { Text(if (ar) "افحص الصفحة تاني" else "Scan the page again") }
        }
    }
}
