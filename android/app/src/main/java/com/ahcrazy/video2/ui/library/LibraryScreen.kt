package com.ahcrazy.video2.ui.library

import com.ahcrazy.video2.data.AudioOnly
import com.ahcrazy.video2.data.VideoDigest

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Transform
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.LibraryFolder
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.util.L10n
import com.ahcrazy.video2.core.util.CueHit
import com.ahcrazy.video2.core.util.MagicDuration
import com.ahcrazy.video2.core.util.SubtitleText
import com.ahcrazy.video2.data.LibraryStore
import com.ahcrazy.video2.data.backup.LibraryTransfer
import com.ahcrazy.video2.ui.components.EmptyState
import com.ahcrazy.video2.ui.player.sharePlayerFile
import com.ahcrazy.video2.ui.theme.ScreenTitle
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.appear
import com.ahcrazy.video2.ui.theme.pressScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun LibraryScreen(
    ar: Boolean, onPlay: (SavedVideo) -> Unit, onTranslate: (SavedVideo) -> Unit,
    onReview: (SavedVideo) -> Unit, onDub: (SavedVideo) -> Unit, onConvert: () -> Unit,
    onPlayAt: (SavedVideo, Double) -> Unit = { video, _ -> onPlay(video) }, onDubControl: () -> Unit = {},
    onOpenDownloads: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val app = (ctx as android.app.Activity).app()
    val library = app.library
    val videos by library.videos.collectAsStateWithLifecycle()
    val folders by library.folders.collectAsStateWithLifecycle()
    val liveDownloads by app.downloads.jobs.collectAsStateWithLifecycle()
    val liveTranslations by app.translations.jobs.collectAsStateWithLifecycle()
    val runningDubs by com.ahcrazy.video2.data.dubbing.DubBackground.running.collectAsStateWithLifecycle()
    val dubProgress by com.ahcrazy.video2.data.dubbing.DubBackground.progress.collectAsStateWithLifecycle()
    val digests by app.videoNotes.notes.collectAsStateWithLifecycle()
    val digestBusy by app.videoNotes.busy.collectAsStateWithLifecycle()
    val digestError by app.videoNotes.error.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val snackbars = remember { SnackbarHostState() }
    val lang = if (ar) "ar" else "en"
    var query by rememberSaveable { mutableStateOf("") }
    var folderFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var audioOnly by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SavedVideo?>(null) }
    var deleting by remember { mutableStateOf<SavedVideo?>(null) }
    var titleInput by remember { mutableStateOf("") }
    var newFolder by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var archiveSheet by rememberSaveable { mutableStateOf(false) }
    var archiveVideoId by rememberSaveable { mutableStateOf<String?>(null) }
    val archiveResult by app.libraryBackup.result.collectAsStateWithLifecycle()
    LaunchedEffect(archiveResult) {
        if (archiveResult?.let { it.action == LibraryTransfer.RESTORE && it.report != null } == true) {
            query = ""
            folderFilter = null
            audioOnly = false
        }
    }

    fun warn(message: String) { scope.launch { snackbars.showSnackbar(message) } }
    // One tap: transcribe and translate when needed, then dub, all in the background with the options of the last Gemini dub.
    fun autoDub(video: SavedVideo) {
        when (com.ahcrazy.video2.data.dubbing.OneTapDub.start(ctx, video.id)) {
            com.ahcrazy.video2.data.dubbing.OneTapResult.STARTED -> warn(if (ar) "بدأت الدبلجة في الخلفية. التقدم في الرئيسية وهييجيلك إشعار لما تخلص."
                else "Dubbing started in the background. Progress is on the home strip; you will get a notification when it is done.")
            com.ahcrazy.video2.data.dubbing.OneTapResult.ALREADY_RUNNING -> warn(if (ar) "الدبلجة شغالة بالفعل للفيديو ده." else "This video is already being dubbed.")
            com.ahcrazy.video2.data.dubbing.OneTapResult.NEEDS_FIRST_DUB -> {
                warn(if (ar) "اعمل دبلجة واحدة من شاشة الدبلجة الأول عشان أحفظ اختياراتك، وبعدها الزرار ده بيشتغل بلمسة واحدة."
                    else "Run one dub from the dubbing screen first so your choices are saved; then this button works with one tap.")
                onDub(video)
            }
            com.ahcrazy.video2.data.dubbing.OneTapResult.NO_VIDEO -> Unit
        }
    }
    fun editLibrary(action: () -> Unit) {
        scope.launch {
            try { withContext(Dispatchers.IO) { action() } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { snackbars.showSnackbar(if (ar) "ما قدرناش نحفظ التغيير" else "Couldn't save the change") }
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty() || importing) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val added = try {
                withContext(Dispatchers.IO) {
                    uris.count { uri ->
                        try {
                            importToLibrary(library, ctx.contentResolver, uri, if (ar) "ملف مستورد" else "Imported file")
                            true
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { false }
                    }
                }
            } finally { importing = false }
            if (added > 0) { folderFilter = null; audioOnly = false; query = "" }
            if (added < uris.size) snackbars.showSnackbar(if (ar) "بعض الملفات ما اتضافتش. راجع المساحة وصلاحية الملف." else
                "Some files couldn't be imported. Check free space and file access.")
        }
    }
    LaunchedEffect(digestError) {
        digestError?.let { snackbars.showSnackbar(it); app.videoNotes.clearError() }
    }
    var savingAudio by remember { mutableStateOf(false) }
    fun saveAudioOnly(video: SavedVideo) {
        if (savingAudio) return
        savingAudio = true
        scope.launch {
            snackbars.showSnackbar(if (ar) "بنستخرج الصوت…" else "Extracting the sound…")
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try { AudioOnly.save(library, video, if (ar) " (صوت)" else " (audio)"); null }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { e.message ?: (if (ar) "ما قدرناش نستخرج الصوت" else "Couldn't extract the sound") }
            }
            savingAudio = false
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(result ?: if (ar) "اتحفظ الصوت في المكتبة" else "Sound saved to the library")
        }
    }
    val importFiles: () -> Unit = { focus.clearFocus(); importer.launch(arrayOf("video/*", "audio/*")) }
    val term = query.trim()
    val filtered = remember(videos, folderFilter, audioOnly, term, digests) {
        videos.filter { (folderFilter == null || it.folderId == folderFilter) &&
            (!audioOnly || it.kind.isAudioFile) && (term.isEmpty() || it.title.contains(term, ignoreCase = true) || digests[it.id]?.matches(term) == true) }
    }
    // Search inside the captions of every video, off the UI thread.
    val captionHits by produceState(emptyList<Pair<SavedVideo, CueHit>>(), videos, folderFilter, audioOnly, term) {
        value = emptyList()
        if (term.length < 2) return@produceState
        delay(300)
        value = withContext(Dispatchers.IO) {
            videos.asSequence()
                .filter { (folderFilter == null || it.folderId == folderFilter) && (!audioOnly || it.kind.isAudioFile) }
                .flatMap { video ->
                    ensureActive()
                    SubtitleText.search(SubtitleText.load(video.subtitleFiles), term, 10).asSequence().map { video to it }
                }
                .take(40).toList()
        }
    }
    val featured = remember(videos, folderFilter, audioOnly, term) {
        if (term.isEmpty() && folderFilter == null && !audioOnly) libraryResumeCandidate(videos) else null
    }

    // No backdrop of its own: the app's themed sky shows through.
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.align(Alignment.TopCenter).widthIn(max = 740.dp).fillMaxSize().testTag("library.feed"),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 22.dp)) {
            item("heading") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ScreenTitle(if (ar) "المكتبة" else "Library", Modifier.weight(1f))
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Filled.MoreVert, if (ar) "خيارات المكتبة" else "Library options", tint = V2.TextDim)
                        }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(if (ar) "نسخ احتياطي واسترجاع" else "Backup & restore") },
                                modifier = Modifier.testTag("library.backup"),
                                onClick = { menu = false; archiveVideoId = null; archiveSheet = true })
                            DropdownMenuItem(text = { Text(if (ar) "مجلد جديد" else "New folder") },
                                leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null) },
                                onClick = { menu = false; titleInput = ""; newFolder = true })
                            DropdownMenuItem(text = { Text(if (ar) "شاشة تحكم الدبلجة" else "Dubbing control") },
                                leadingIcon = { Icon(Icons.Outlined.Waves, null) }, modifier = Modifier.testTag("library.dubcontrol"),
                                onClick = { menu = false; onDubControl() })
                            DropdownMenuItem(text = { Text(if (ar) "تحويل ملف" else "Convert a file") },
                                leadingIcon = { Icon(Icons.Outlined.Transform, null) }, onClick = { menu = false; onConvert() })
                        }
                    }
                    FilledTonalIconButton(onClick = importFiles, enabled = !importing,
                        modifier = Modifier.size(48.dp).testTag("library.import"),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = V2.CardSoft, contentColor = V2.Accent)) {
                        if (importing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Outlined.UploadFile, L10n.t(lang, "lib.import"))
                    }
                }
            }
            item("search") {
                OutlinedTextField(query, { query = it },
                    Modifier.fillMaxWidth().padding(top = 14.dp).testTag("library.search"),
                    placeholder = { Text(L10n.t(lang, "lib.search"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Outlined.Search, null, tint = V2.TextDim) },
                    trailingIcon = if (query.isNotEmpty()) {{
                        IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, if (ar) "امسح البحث" else "Clear search") }
                    }} else null,
                    singleLine = true, shape = RoundedCornerShape(28.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = V2.Card, unfocusedContainerColor = V2.Card.copy(alpha = .64f),
                        focusedBorderColor = V2.Accent, unfocusedBorderColor = V2.Divider),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
            }
            item("filters") {
                LazyRow(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp).testTag("library.folders"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item("all") { LibraryChip(if (ar) "الكل" else "All", folderFilter == null && !audioOnly) {
                        folderFilter = null; audioOnly = false
                    } }
                    if (audioOnly || videos.any { it.kind.isAudioFile }) item("audio") {
                        LibraryChip(if (ar) "صوت" else "Audio", audioOnly) { folderFilter = null; audioOnly = true }
                    }
                    items(folders, key = { "folder:${it.id}" }) { folder ->
                        LibraryChip(folder.name, folderFilter == folder.id) { folderFilter = folder.id; audioOnly = false }
                    }
                }
            }
            if (term.isEmpty() && folderFilter == null && !audioOnly) item("home-live") {
                HomeLive(ar, videos, onPlay, onTranslate, onOpenDownloads, liveDownloads, liveTranslations, runningDubs, dubProgress, onDub)
            }
            if (featured != null) item("resume") {
                Text(L10n.t(lang, "lib.continue"), style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
                ResumeCover(featured, ar) { focus.clearFocus(); onPlay(featured) }
            }
            if (videos.isEmpty()) item("empty") {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    EmptyState(Icons.Outlined.VideoLibrary, L10n.t(lang, "lib.empty"), L10n.t(lang, "lib.empty.hint"))
                    Button(onClick = importFiles, enabled = !importing) { Text(L10n.t(lang, "lib.import")) }
                }
            } else {
                item("shelf-title") {
                    Text(when {
                        term.isNotEmpty() -> if (ar) "نتائج البحث" else "Search results"
                        audioOnly -> if (ar) "ملفات الصوت" else "Audio files"
                        else -> if (ar) "فيديوهاتي" else "My videos"
                    }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = if (featured != null) 23.dp else 4.dp, bottom = 5.dp))
                }
                if (filtered.isEmpty() && captionHits.isEmpty()) item("no-match") {
                    EmptyState(Icons.Outlined.Search, if (ar) "مفيش ملفات هنا" else "No matching files",
                        if (ar) "جرّب كلمة تانية أو اختار «الكل»." else "Try another search or select All.")
                }
                items(filtered, key = { "video:${it.id}" }) { video ->
                    Box(Modifier.animateItem().appear(key = "video:${video.id}")) {
                    LibraryVideoRow(video, ar, folders, digest = digests[video.id], digestBusy = video.id in digestBusy,
                        onAudio = { saveAudioOnly(video) }, onDigest = { app.videoNotes.request(video.id) },
                        onPlay = { focus.clearFocus(); onPlay(video) },
                        onTranslate = { onTranslate(video) }, onReview = { onReview(video) }, onDub = { onDub(video) },
                        onAutoDub = { autoDub(video) },
                        onRename = { editing = video; titleInput = video.title }, onDelete = { deleting = video },
                        onBackup = { archiveVideoId = video.id; archiveSheet = true },
                        onShare = {
                            if (!sharePlayerFile(ctx, video)) warn(if (ar) "المشاركة مش متاحة للملف ده" else "Couldn't share this file")
                        }, onMove = { id -> editLibrary { library.setFolder(video, id) } })
                    }
                }
                if (captionHits.isNotEmpty()) {
                    item("captions-title") {
                        Text(if (ar) "داخل الترجمة" else "Inside captions", style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(top = 18.dp, bottom = 5.dp))
                    }
                    items(captionHits, key = { (video, hit) -> "caption:${video.id}:${hit.cue.index}" }) { (video, hit) ->
                        Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { focus.clearFocus(); onPlayAt(video, hit.cue.startSec) }
                            .padding(vertical = 9.dp)) {
                            Text("▶ ${SubtitleText.stamp(hit.cue.startSec)} · ${video.title}", style = MaterialTheme.typography.labelMedium,
                                color = V2.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(hit.text, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider(color = V2.Divider)
                    }
                }
            }
        }
        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter))
    }

    if (archiveSheet) {
        val selected = videos.firstOrNull { it.id == archiveVideoId }
        LibraryBackupSheet(app, ar, selected, archiveVideoId, canSave = !importing &&
            (if (archiveVideoId != null) selected != null else videos.isNotEmpty())) { archiveSheet = false }
    }
    if (editing != null || newFolder) {
        val target = editing
        fun dismiss() { editing = null; newFolder = false }
        AlertDialog(onDismissRequest = ::dismiss,
            title = { Text(if (target != null) L10n.t(lang, "lib.rename") else if (ar) "مجلد جديد" else "New folder") },
            text = { OutlinedTextField(titleInput, { titleInput = it }, singleLine = true,
                label = { Text(if (ar) "الاسم" else "Name") }) },
            confirmButton = { TextButton(enabled = titleInput.isNotBlank(), onClick = {
                val name = titleInput.trim()
                dismiss()
                editLibrary { if (target != null) library.rename(target, name) else library.createFolder(name) }
            }) { Text(if (ar) "حفظ" else "Save") } },
            dismissButton = { TextButton(onClick = ::dismiss) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
    deleting?.let { video ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(if (ar) "تمسح الملف؟" else "Delete this file?") },
            text = { Text(if (ar) "«${video.title}» وأي ترجمة ودبلجة محفوظة معاه هيتحذفوا من المكتبة." else
                "“${video.title}” and its saved captions and dubbed audio will be removed from the library.") },
            confirmButton = { TextButton(onClick = { deleting = null; editLibrary { library.delete(video) } }) {
                Text(L10n.t(lang, "lib.delete"), color = V2.Danger)
            } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
}

@Composable
private fun LibraryChip(label: String, active: Boolean, onClick: () -> Unit) {
    FilterChip(selected = active, onClick = onClick, shape = CircleShape,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.widthIn(max = 190.dp).heightIn(min = 48.dp),
        colors = FilterChipDefaults.filterChipColors(containerColor = V2.Card.copy(alpha = .62f), labelColor = V2.TextDim,
            selectedContainerColor = V2.Accent.copy(alpha = .19f), selectedLabelColor = V2.Accent))
}

@Composable
private fun ResumeCover(video: SavedVideo, ar: Boolean, onPlay: () -> Unit) {
    val art by libraryArtwork(video)
    val fraction = (video.durationSec ?: art.duration)?.let { duration ->
        if (duration.isFinite() && duration > 0) (video.lastPositionSec / duration).toFloat().coerceIn(0f, 1f) else null
    }
    val shape = RoundedCornerShape(24.dp)
    Box(Modifier.fillMaxWidth().heightIn(max = 320.dp).aspectRatio(16f / 9f).appear().pressScale().clip(shape)
        .border(1.dp, Brush.linearGradient(listOf(V2.Accent.copy(alpha = .75f), Color.White.copy(alpha = .08f), V2.Accent.copy(alpha = .3f))), shape)
        .testTag("library.resume").clickable(role = Role.Button,
            onClickLabel = if (ar) "كمّل المشاهدة" else "Resume playback", onClick = onPlay)) {
        LibraryCover(video, art, Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to Color.Transparent,
            .32f to Color.Transparent, 1f to Color(0xF0050A15))))
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(15.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(video.title, style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Content),
                    color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(MagicDuration.format(video.lastPositionSec), style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                    color = V2.TextDim, maxLines = 1)
                if (fraction != null) LinearProgressIndicator(progress = { fraction },
                    Modifier.widthIn(max = 240.dp).fillMaxWidth().height(3.dp).clip(CircleShape),
                    color = V2.Accent, trackColor = Color.White.copy(alpha = .22f))
            }
            Surface(Modifier.size(48.dp), shape = CircleShape, color = V2.Action.copy(alpha = .82f), border = BorderStroke(1.dp, Color(0x73FFFFFF))) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.PlayArrow, null, tint = Color.White) }
            }
        }
    }
}

@Composable
private fun LibraryVideoRow(video: SavedVideo, ar: Boolean, folders: List<LibraryFolder>, digest: VideoDigest?, digestBusy: Boolean,
                            onAudio: () -> Unit, onDigest: () -> Unit, onPlay: () -> Unit,
                            onTranslate: () -> Unit, onReview: () -> Unit, onDub: () -> Unit, onAutoDub: () -> Unit,
                            onRename: () -> Unit, onDelete: () -> Unit, onShare: () -> Unit, onBackup: () -> Unit,
                            onMove: (String?) -> Unit) {
    val art by libraryArtwork(video)
    val duration = video.durationSec?.takeIf { it.isFinite() && it > 0 } ?: art.duration
    val lang = if (ar) "ar" else "en"
    var menu by remember { mutableStateOf(false) }
    var tracksOpen by remember { mutableStateOf(false) }
    if (tracksOpen) SubtitleTracksSheet(video.id, ar) { tracksOpen = false }
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 70.dp).testTag("library.video.${video.id}"),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).pressScale(.98f).clip(RoundedCornerShape(13.dp)).clickable(role = Role.Button,
                onClickLabel = L10n.t(lang, "lib.play"), onClick = onPlay).padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.width(96.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))) {
                    LibraryCover(video, art, Modifier.matchParentSize())
                    // How far this file has been watched.
                    val watched = duration?.takeIf { video.lastPositionSec > 5 }
                        ?.let { (video.lastPositionSec / it).toFloat().coerceIn(0f, 1f) }
                    if (watched != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp)
                        .background(Color.Black.copy(alpha = .55f))) {
                        Box(Modifier.fillMaxWidth(watched).fillMaxHeight().background(V2.Accent))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(video.title, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        val detail = duration?.let { MagicDuration.format(it) } ?: if (ar) video.kind.titleAr else video.kind.titleEn
                        Text(detail, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = V2.TextDim, modifier = Modifier.weight(1f, fill = false))
                        if (video.subtitleFiles.isNotEmpty()) Icon(Icons.Outlined.ClosedCaption,
                            if (ar) "مع ترجمة" else "Has captions", Modifier.size(16.dp), tint = V2.Accent)
                    }
                    if (digest != null) {
                        Text(digest.summary.lines().first(), style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                            maxLines = 2, overflow = TextOverflow.Ellipsis, color = V2.TextDim)
                        if (digest.tags.isNotEmpty()) Text(digest.tags.take(4).joinToString("  ") { "#$it" },
                            style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Content),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = V2.Accent)
                    } else if (digestBusy) Text(if (ar) "بنكتب الملخص…" else "Writing the summary…",
                        style = MaterialTheme.typography.labelSmall, color = V2.TextDim)
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, if (ar) "خيارات الملف" else "File options", tint = V2.TextDim) }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(L10n.t(lang, "lib.play")) }, onClick = { menu = false; onPlay() })
                    DropdownMenuItem(text = { Text(if (ar) "ترجمة الفيديو" else "Translate video") },
                        leadingIcon = { Icon(Icons.Outlined.ClosedCaption, null) }, onClick = { menu = false; onTranslate() })
                    DropdownMenuItem(text = { Text(if (ar) "مراجعة وتعديل الترجمة" else "Review & edit subtitles") }, onClick = { menu = false; onReview() })
                    if (video.subtitleTracks.isNotEmpty()) DropdownMenuItem(
                        text = { Text(if (ar) "ترجمات الصفحة (${video.subtitleTracks.size})" else "Page subtitles (${video.subtitleTracks.size})") },
                        leadingIcon = { Icon(Icons.Outlined.ClosedCaption, null) }, onClick = { menu = false; tracksOpen = true })
                    if (!video.hasDubbedAudio) DropdownMenuItem(text = { Text(if (ar) "دبلج تلقائياً (بلمسة واحدة)" else "Dub automatically (one tap)") },
                            leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null) }, onClick = { menu = false; onAutoDub() })
                    DropdownMenuItem(text = { Text(if (ar) { if (video.hasDubbedAudio) "إعادة الدبلجة" else "دبلجة" }
                        else if (video.hasDubbedAudio) "Dub again" else "Arabic dub") },
                        leadingIcon = { Icon(Icons.Outlined.Waves, null) }, onClick = { menu = false; onDub() })
                    if (video.hasSubtitles) DropdownMenuItem(text = { Text(if (ar) { if (digest == null) "اكتب ملخص وتاجات" else "حدّث الملخص والتاجات" }
                        else if (digest == null) "Write summary and tags" else "Refresh summary and tags") },
                        enabled = !digestBusy, onClick = { menu = false; onDigest() })
                    if (!video.kind.isAudioFile) DropdownMenuItem(
                        text = { Text(if (ar) "احفظ الصوت فقط (M4A)" else "Save sound only (M4A)") }, onClick = { menu = false; onAudio() })
                    DropdownMenuItem(text = { Text(if (ar) "مشاركة" else "Share") }, enabled = video.kind != MediaKind.HLS,
                        onClick = { menu = false; onShare() })
                    DropdownMenuItem(text = { Text(if (ar) "نسخة بالفيديو والترجمة" else "Back up with subtitles") },
                        onClick = { menu = false; onBackup() })
                    if (folders.isNotEmpty()) {
                        DropdownMenuItem(text = { Text(if (ar) "بدون مجلد" else "No folder") },
                            leadingIcon = { Icon(Icons.Outlined.Folder, null) }, onClick = { menu = false; onMove(null) })
                        folders.forEach { folder -> DropdownMenuItem(text = { Text(folder.name) },
                            leadingIcon = { Icon(Icons.Outlined.Folder, null) }, onClick = { menu = false; onMove(folder.id) }) }
                    }
                    DropdownMenuItem(text = { Text(L10n.t(lang, "lib.rename")) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text(L10n.t(lang, "lib.delete"), color = V2.Danger) }, onClick = { menu = false; onDelete() })
                }
            }
        }
        HorizontalDivider(color = V2.Divider)
    }
}

private fun importToLibrary(library: LibraryStore, resolver: ContentResolver, uri: Uri, fallback: String) {
    val displayName = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { row ->
            if (row.moveToFirst()) row.getString(0) else null
        }
    }.getOrNull()
    val name = (displayName ?: uri.lastPathSegment?.substringAfterLast('/')).orEmpty().trim().take(240).ifBlank { fallback }
    val id = UUID.randomUUID().toString()
    val kind = MediaKind.infer(name, resolver.getType(uri))
    val dest = File(library.videosDir, "$id.${kind.ext}")
    val temporary = File(library.videosDir, "$id.importing")
    try {
        val input = resolver.openInputStream(uri) ?: throw IOException("Can't open selected file")
        input.use { source -> temporary.outputStream().buffered().use { output -> source.copyTo(output) } }
        if (temporary.length() <= 0 || !temporary.renameTo(dest)) throw IOException("Can't save selected file")
        library.add(SavedVideo(id = id, title = name, sourceUrl = uri.toString(), localPath = dest.absolutePath,
            kind = kind, fileSize = dest.length(), extractionMethod = "import"))
    } catch (e: Exception) {
        dest.delete()
        throw e
    } finally { temporary.delete() }
}
