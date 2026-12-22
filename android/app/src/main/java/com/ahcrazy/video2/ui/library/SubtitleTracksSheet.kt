package com.ahcrazy.video2.ui.library

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.model.SubLang
import com.ahcrazy.video2.core.util.SubtitleTracks
import com.ahcrazy.video2.core.util.TrackEdit
import com.ahcrazy.video2.data.SubtitleTrackStore
import com.ahcrazy.video2.data.dubbing.DubExport
import com.ahcrazy.video2.data.dubbing.exportStem
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val translateTargets = listOf(SubLang.AR, SubLang.EN, SubLang.FR, SubLang.ES, SubLang.DE, SubLang.TR, SubLang.RU, SubLang.IT)

private fun trackTitle(key: String, ar: Boolean): String {
    val lang = key.substringBefore('-')
    return SubtitleTracks.languageName(lang, ar)?.let { name -> if (key.contains('-')) "$name (${key.substringAfter('-')})" else name } ?: key
}

/** All subtitle tracks saved with a video: view and edit text and timing, delete, export, use for dubbing, translate to another language. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleTracksSheet(videoId: String, ar: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val app = (ctx as Activity).app()
    val videos by app.library.videos.collectAsStateWithLifecycle()
    val video = videos.firstOrNull { it.id == videoId }
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var translating by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    if (video == null) { onClose(); return }

    ModalBottomSheet(onDismissRequest = onClose, containerColor = V2.Card, contentColor = V2.Text) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.83f).testTag("subtitle.tracks"),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(if (ar) "ترجمات الفيديو" else "Video subtitles", style = MaterialTheme.typography.titleLarge)
                Text(if (ar) "الترجمات اللي اتحمّلت من الصفحة. الدبلجة بتستخدم «الترجمة» لو موجودة، وإلا «الأصل»، من غير تفريغ ولا ترجمة تاني."
                    else "Tracks saved from the page. Dubbing uses the Translation track if set, otherwise the Original, with no transcribing or translating.",
                    color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
                note?.let { Text(it, color = V2.Mint, style = MaterialTheme.typography.bodySmall) }
                OutlinedButton(enabled = !busy, modifier = Modifier.padding(top = 8.dp), onClick = {
                    busy = true
                    note = if (ar) "بقرا النص اللي على الشاشة…" else "Reading text on screen…"
                    scope.launch {
                        try {
                            val target = if (ar) com.ahcrazy.video2.core.model.SubLang.AR else com.ahcrazy.video2.core.model.SubLang.EN
                            val (cues, placed) = app.translations.onScreenText(video, target) { part, total ->
                                note = if (ar) "بقرا النص اللي على الشاشة… جزء $part من $total" else "Reading text on screen… part $part of $total"
                            }
                            val key = withContext(Dispatchers.IO) {
                                SubtitleTrackStore.add(app.library, video, "onscreen-${target.code}", cues)?.also { k ->
                                    app.library.byId(video.id)?.subtitleTracks?.get(k)?.let { path ->
                                        runCatching { com.ahcrazy.video2.data.OnScreenText.savePlacements(java.io.File(path), placed) }
                                    }
                                }
                            }
                            note = if (key != null) (if (ar) "اتضافت ترجمة النص المكتوب على الشاشة كمسار جديد" else "On-screen text track added")
                                else if (ar) "ملقيتش نص مقروء على الشاشة" else "No readable text found on screen"
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { note = (if (ar) "فشلت القراءة: " else "Failed: ") + (e.message ?: e.javaClass.simpleName) }
                        finally { busy = false }
                    }
                }) { Text(if (ar) "ترجم النص المكتوب على الشاشة (Gemini)" else "Translate text on screen (Gemini)", fontSize = 12.sp) }
            }
            if (video.subtitleTracks.isEmpty()) item {
                Text(if (ar) "مفيش ترجمات محفوظة مع الفيديو ده. لما تحمّل فيديو من صفحة فيها ترجمات، علّم اللغات اللي عايزها في نافذة التحميل."
                    else "No tracks saved with this video. When downloading from a page that offers subtitles, tick the languages in the download sheet.",
                    color = V2.TextDim)
            }
            items(video.subtitleTracks.keys.sorted(), key = { it }) { key ->
                val count by produceState(0, video.subtitleTracks[key]) { value = withContext(Dispatchers.IO) { SubtitleTrackStore.cues(video, key).size } }
                val (asOrig, asTarget) = SubtitleTrackStore.isBound(video, key)
                Surface(Modifier.fillMaxWidth().testTag("subtitle.track.$key"), shape = RoundedCornerShape(14.dp), color = V2.CardSoft) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(trackTitle(key, ar) + " · " + (if (ar) "$count سطر" else "$count lines"), style = MaterialTheme.typography.titleSmall)
                        val roles = listOfNotNull(if (asTarget) (if (ar) "الترجمة للدبلجة" else "Translation for dubbing") else null,
                            if (asOrig) (if (ar) "الأصل للدبلجة" else "Original for dubbing") else null)
                        if (roles.isNotEmpty()) Text(roles.joinToString(" · "), color = V2.Mint, style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            OutlinedButton(onClick = { editing = key }) { Text(if (ar) "عرض وتعديل" else "View & edit", fontSize = 12.sp) }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) {
                                        val f = File(File(ctx.cacheDir, "export-dub").apply { mkdirs() }, exportStem(video.title, "subtitles") + "-$key.srt")
                                        File(video.subtitleTracks.getValue(key)).copyTo(f, overwrite = true); f
                                    } }.onSuccess { DubExport.share(ctx, it, "application/x-subrip", video.title) }
                                        .onFailure { note = (if (ar) "فشل التصدير: " else "Export failed: ") + (it.message ?: "") }
                                }
                            }) { Text(if (ar) "تصدير SRT" else "Export SRT", fontSize = 12.sp) }
                            OutlinedButton(enabled = !asTarget, onClick = {
                                scope.launch(Dispatchers.IO) { SubtitleTrackStore.bind(app.library, video, key, asTarget = true) }
                                note = if (ar) "هتتستخدم كترجمة في الدبلجة" else "Dubbing will use it as the translation"
                            }) { Text(if (ar) "استخدمها كترجمة للدبلجة" else "Use as dubbing translation", fontSize = 12.sp) }
                            OutlinedButton(enabled = !asOrig, onClick = {
                                scope.launch(Dispatchers.IO) { SubtitleTrackStore.bind(app.library, video, key, asTarget = false) }
                                note = if (ar) "هتتستخدم كأصل في الدبلجة" else "Dubbing will use it as the original"
                            }) { Text(if (ar) "استخدمها كأصل" else "Use as original", fontSize = 12.sp) }
                            OutlinedButton(enabled = !busy, onClick = { translating = if (translating == key) null else key }) {
                                Text(if (ar) "ترجم منها للغة تانية" else "Translate to another language", fontSize = 12.sp)
                            }
                            TextButton(onClick = { deleting = key }) { Text(if (ar) "حذف" else "Delete", color = V2.Danger, fontSize = 12.sp) }
                        }
                        if (translating == key) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            translateTargets.filter { it.code != key.substringBefore('-') }.forEach { target ->
                                Button(enabled = !busy, onClick = {
                                    translating = null; busy = true
                                    note = if (ar) "بترجم إلى ${target.nameAr}…" else "Translating to ${target.englishName}…"
                                    scope.launch {
                                        try {
                                            val cues = app.translations.translateTrack(video, key, target)
                                            val newKey = withContext(Dispatchers.IO) {
                                                SubtitleTrackStore.add(app.library, video, target.code, cues)?.also {
                                                    SubtitleTrackStore.bind(app.library, video, key, asTarget = false)
                                                    SubtitleTrackStore.bind(app.library, video, it, asTarget = true)
                                                }
                                            }
                                            note = if (newKey != null) (if (ar) "الترجمة اتحفظت واتربطت بالدبلجة" else "Translation saved and linked to dubbing")
                                                else if (ar) "الترجمة رجعت فاضية" else "The translation came back empty"
                                        } catch (e: CancellationException) { throw e }
                                        catch (e: Exception) { note = (if (ar) "فشلت الترجمة: " else "Translation failed: ") + (e.message ?: e.javaClass.simpleName) }
                                        finally { busy = false }
                                    }
                                }) { Text(if (ar) target.nameAr else target.englishName, fontSize = 12.sp) }
                            }
                        }
                    }
                }
            }
        }
    }
    deleting?.let { key ->
        AlertDialog(onDismissRequest = { deleting = null },
            title = { Text(if (ar) "نحذف الترجمة دي؟" else "Delete this track?") },
            text = { Text(trackTitle(key, ar)) },
            confirmButton = { TextButton(onClick = {
                deleting = null
                scope.launch(Dispatchers.IO) { SubtitleTrackStore.delete(app.library, video, key) }
            }) { Text(if (ar) "احذف" else "Delete", color = V2.Danger) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
    editing?.let { key -> TrackEditor(video, key, ar, onClose = { editing = null }, onSaved = { note = it }) }
}

private class EditRow(start: String, end: String, text: String) {
    var start by mutableStateOf(start)
    var end by mutableStateOf(end)
    var text by mutableStateOf(text)
}

@Composable
private fun TrackEditor(video: SavedVideo, key: String, ar: Boolean, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val app = (LocalContext.current as Activity).app()
    val scope = rememberCoroutineScope()
    val rows = remember(key) { mutableStateListOf<EditRow>() }
    var loaded by remember(key) { mutableStateOf(false) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(key) {
        val cues = withContext(Dispatchers.IO) { SubtitleTrackStore.cues(video, key) }
        rows.clear(); rows.addAll(cues.map { EditRow(TrackEdit.formatTime(it.startSec), TrackEdit.formatTime(it.endSec), it.original) })
        loaded = true
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = V2.Bg) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, if (ar) "إغلاق" else "Close") }
                    Text(trackTitle(key, ar), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Button(enabled = loaded, onClick = {
                        val out = ArrayList<SubCue>()
                        for ((i, r) in rows.withIndex()) {
                            val s = TrackEdit.parseTime(r.start); val e = TrackEdit.parseTime(r.end)
                            if (s == null || e == null || e <= s) { error = if (ar) "التوقيت غلط في السطر ${i + 1}" else "Bad timing on line ${i + 1}"; return@Button }
                            out += SubCue(i, s, e, original = r.text)
                        }
                        error = null
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { SubtitleTrackStore.save(app.library, video, key, out) }
                            if (ok) { onSaved(if (ar) "التعديلات اتحفظت" else "Changes saved"); onClose() }
                            else error = if (ar) "ما اتحفظش (المسار فاضي؟)" else "Not saved (empty track?)"
                        }
                    }, modifier = Modifier.testTag("subtitle.editor.save")) { Text(if (ar) "حفظ" else "Save") }
                }
                error?.let { Text(it, color = V2.Danger, style = MaterialTheme.typography.bodySmall) }
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(rows) { i, row ->
                        Surface(shape = RoundedCornerShape(12.dp), color = V2.CardSoft) {
                            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text("${i + 1}", color = V2.TextDim, style = MaterialTheme.typography.labelSmall)
                                    OutlinedTextField(row.start, { row.start = it }, Modifier.weight(1f), singleLine = true,
                                        label = { Text(if (ar) "البداية" else "Start", fontSize = 10.sp) },
                                        textStyle = TextStyle(fontSize = 13.sp, textDirection = TextDirection.Ltr))
                                    OutlinedTextField(row.end, { row.end = it }, Modifier.weight(1f), singleLine = true,
                                        label = { Text(if (ar) "النهاية" else "End", fontSize = 10.sp) },
                                        textStyle = TextStyle(fontSize = 13.sp, textDirection = TextDirection.Ltr))
                                    IconButton(onClick = { rows.removeAt(i) }) { Icon(Icons.Filled.Delete, if (ar) "احذف السطر" else "Delete line", tint = V2.Danger) }
                                }
                                OutlinedTextField(row.text, { row.text = it }, Modifier.fillMaxWidth(),
                                    textStyle = TextStyle(fontSize = 14.sp, textDirection = TextDirection.Content))
                            }
                        }
                    }
                }
            }
        }
    }
}
