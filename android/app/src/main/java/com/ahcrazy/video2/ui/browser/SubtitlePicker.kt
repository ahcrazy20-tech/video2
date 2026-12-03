package com.ahcrazy.video2.ui.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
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
internal fun SubtitlePicker(ar: Boolean, page: String, modifier: Modifier = Modifier) {
    val tracks = SubtitleCatalog.tracks(page)
    if (tracks.isEmpty()) return
    val selected = SubtitleCatalog.selected(page)
    Surface(modifier.fillMaxWidth().testTag("subtitles.picker"), shape = RoundedCornerShape(14.dp), color = V2.CardSoft) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (ar) "ترجمات موجودة في الصفحة (${tracks.size})" else "Subtitles found on this page (${tracks.size})",
                style = MaterialTheme.typography.titleSmall)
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
        }
    }
}
