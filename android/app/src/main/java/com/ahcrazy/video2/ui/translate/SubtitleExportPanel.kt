package com.ahcrazy.video2.ui.translate

import androidx.compose.material3.FilterChip
import com.ahcrazy.video2.data.dubbing.DubExport
import com.ahcrazy.video2.data.SubtitleTrackStore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.SubtitleExport
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.player.sharePlayerFile
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Share the subtitles of a video: a clean SRT, the video with its SRT, or a new video with the subtitles burned in. */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SubtitleExportPanel(video: SavedVideo, cues: List<SubCue>, ar: Boolean) {
    val ctx = LocalContext.current
    val app = (ctx as android.app.Activity).app()
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Int?>(null) }
    val hasTranslation = cues.any { it.translated.isNotBlank() }
    val mode = if (hasTranslation) "bilingual" else "original"
    var withDub by remember { mutableStateOf(video.hasDubbedAudio) }
    var textScale by remember { mutableStateOf(1f) }
    // The on-screen text track (made from the subtitle tracks sheet), if this video has one.
    val signsKey = video.subtitleTracks.keys.firstOrNull { it.startsWith("onscreen-") }
    var withSigns by remember { mutableStateOf(false) }
    fun share(withVideo: Boolean) {
        scope.launch {
            val srt = withContext(Dispatchers.IO) { SubtitleExport.writeSrt(ctx, video, cues, if (hasTranslation) "translated" else "original") }
            if (!SubtitleExport.share(ctx, video, srt, withVideo)) message = if (ar) "المشاركة مش متاحة للملف ده" else "Couldn't share this file"
        }
    }
    GlassCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (ar) "تصدير بالترجمة" else "Export with subtitles", fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { share(false) }, enabled = cues.isNotEmpty()) { Text(if (ar) "شارك ملف SRT" else "Share SRT", fontSize = 12.sp) }
                OutlinedButton(onClick = { share(true) }, enabled = cues.isNotEmpty() && video.kind != MediaKind.HLS) {
                    Text(if (ar) "شارك الفيديو + SRT" else "Share video + SRT", fontSize = 12.sp)
                }
                OutlinedButton(onClick = {
                    progress = 0
                    message = null
                    scope.launch {
                        try {
                            // With the dubbed voice: first build the dubbed video, then write the subtitles onto it.
                            val dubbed = if (withDub && video.hasDubbedAudio) DubExport.video(ctx, video,
                                app.musicSeparator.musicFile(video.id).takeIf { app.musicSeparator.isReady(video.id) }) { progress = it / 2 } else null
                            val saved = SubtitleExport.burn(ctx, app.library, video, cues, bilingual = mode == "bilingual",
                                titleSuffix = if (ar) " (بترجمة)" else " (subtitled)", sourceOverride = dubbed, textScale = textScale,
                                onProgress = { progress = if (dubbed != null) 50 + it / 2 else it },
                                topCues = if (withSigns && signsKey != null) withContext(Dispatchers.IO) { SubtitleTrackStore.cues(video, signsKey) } else emptyList(),
                                placed = if (withSigns && signsKey != null) withContext(Dispatchers.IO) {
                                    video.subtitleTracks[signsKey]?.let { com.ahcrazy.video2.data.OnScreenText.loadPlacements(java.io.File(it)) }.orEmpty()
                                } else emptyList())
                            message = if (ar) "الفيديو بالترجمة اتحفظ في المكتبة" else "The subtitled video is in your library"
                            sharePlayerFile(ctx, saved)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            message = (if (ar) "ما قدرناش ندمج الترجمة: " else "Couldn't burn the subtitles: ") + (e.message ?: e.javaClass.simpleName)
                        } finally { progress = null }
                    }
                }, enabled = cues.isNotEmpty() && progress == null && (video.kind != MediaKind.HLS || (withDub && video.hasDubbedAudio))) {
                    Text(if (ar) "ادمج الترجمة في الفيديو (تجريبي)" else "Burn subtitles into video (beta)", fontSize = 12.sp)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.75f to (if (ar) "خط صغير" else "Small"), 1f to (if (ar) "وسط" else "Medium"), 1.35f to (if (ar) "كبير" else "Large")).forEach { (scale, label) ->
                    FilterChip(selected = textScale == scale, onClick = { textScale = scale }, label = { Text(label, fontSize = 12.sp) })
                }
                if (signsKey != null) FilterChip(selected = withSigns, onClick = { withSigns = !withSigns },
                    label = { Text(if (ar) "مع ترجمة اللافتات (فوق)" else "With translated signs (top)", fontSize = 12.sp) })
                if (video.hasDubbedAudio) FilterChip(selected = withDub, onClick = { withDub = !withDub },
                    label = { Text(if (ar) "بصوت الدبلجة" else "With the dubbed voice", fontSize = 12.sp) })
            }
            progress?.let { LinearProgressIndicator(progress = { it / 100f }, Modifier.fillMaxWidth(), color = V2.Accent) }
            message?.let { Text(it, fontSize = 11.sp, color = V2.Mint) }
        }
    }
}
