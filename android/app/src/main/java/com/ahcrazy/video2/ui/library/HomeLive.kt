package com.ahcrazy.video2.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.theme.V2

internal fun phaseLabel(phase: TranslationPhase, ar: Boolean): String = when (phase) {
    TranslationPhase.QUEUED -> if (ar) "في الانتظار" else "Queued"
    TranslationPhase.PREPARING -> if (ar) "بيجهّز" else "Preparing"
    TranslationPhase.EXTRACTING -> if (ar) "بيستخرج الصوت" else "Extracting audio"
    TranslationPhase.TRANSCRIBING -> if (ar) "بيفرّغ الكلام" else "Transcribing"
    TranslationPhase.REFINING -> if (ar) "بيصحّح النص" else "Refining"
    TranslationPhase.TRANSLATING -> if (ar) "بيترجم" else "Translating"
    TranslationPhase.SAVING -> if (ar) "بيحفظ" else "Saving"
    else -> ""
}

internal fun isActive(job: TranslationJob) = job.phase in setOf(TranslationPhase.QUEUED, TranslationPhase.PREPARING,
    TranslationPhase.EXTRACTING, TranslationPhase.TRANSCRIBING, TranslationPhase.REFINING, TranslationPhase.TRANSLATING, TranslationPhase.SAVING)

/** Home strip at the top of the library: what is running right now, and the latest dubbed videos to jump straight into. */
@Composable
internal fun HomeLive(ar: Boolean, videos: List<SavedVideo>, onPlay: (SavedVideo) -> Unit,
                      onTranslate: (SavedVideo) -> Unit, onOpenDownloads: () -> Unit,
                      downloads: List<com.ahcrazy.video2.core.model.DownloadJob>, translations: List<TranslationJob>) {
    val busyDownloads = downloads.filter { it.state.isBusy }
    val activeTranslations = translations.filter(::isActive)
    val dubbed = remember(videos) {
        videos.filter { it.hasDubbedAudio }.sortedByDescending { it.dubbedInfo?.createdAt ?: 0L }.take(10)
    }
    if (busyDownloads.isEmpty() && activeTranslations.isEmpty() && dubbed.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (busyDownloads.isNotEmpty() || activeTranslations.isNotEmpty()) {
            Text(if (ar) "شغّال دلوقتي" else "Happening now", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            busyDownloads.take(3).forEach { job ->
                LiveRow(if (ar) "تحميل" else "Download", job.media.title, job.progress.toFloat().coerceIn(0f, 1f)) { onOpenDownloads() }
            }
            activeTranslations.take(3).forEach { job ->
                val video = videos.firstOrNull { it.id == job.videoId }
                LiveRow((if (ar) "ترجمة · " else "Translation · ") + phaseLabel(job.phase, ar), job.videoTitle,
                    job.progress.toFloat().coerceIn(0f, 1f)) { video?.let(onTranslate) }
            }
        }
        if (dubbed.isNotEmpty()) {
            Text(if (ar) "آخر دبلجات" else "Latest dubs", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(dubbed, key = { "dub:" + it.id }) { video ->
                    val art by libraryArtwork(video)
                    Column(Modifier.width(150.dp).clip(RoundedCornerShape(16.dp)).clickable { onPlay(video) }) {
                        LibraryCover(video, art, Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(16.dp)))
                        Text(video.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveRow(kind: String, title: String, fraction: Float, onClick: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable(onClick = onClick)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${(fraction * 100).toInt()}%", fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.padding(start = 8.dp))
            }
            LinearProgressIndicator(progress = { fraction }, Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                color = V2.Accent, trackColor = V2.Divider)
            Text(kind, fontSize = 11.sp, color = V2.TextDim)
        }
    }
}
