package com.ahcrazy.video2.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.media.YouTubeVideo
import com.ahcrazy.video2.core.util.IncomingLink
import com.ahcrazy.video2.data.SmartDownloadRequest
import com.ahcrazy.video2.ui.browser.SmartDownloadDialog
import com.ahcrazy.video2.ui.theme.V2
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Handles links that arrive from outside the app: the Share menu, the widget / quick tile, and a
 * video link found in the clipboard when the app opens (shown as a small «حمّل؟» banner).
 *
 * YouTube links go to the smart download; any other page opens in the browser, where capture takes over.
 */
@Composable
internal fun BoxScope.IncomingLinkHost(
    ar: Boolean, active: Boolean, bannerAllowed: Boolean,
    onOpenBrowser: (String) -> Unit, onOpenDownloads: () -> Unit,
) {
    val activity = LocalContext.current as Activity
    val app = activity.app()
    val pending by IncomingLink.pending.collectAsStateWithLifecycle()
    val pasteWanted by IncomingLink.pasteWanted.collectAsStateWithLifecycle()
    val focused = LocalWindowInfo.current.isWindowFocused
    val maxHeight by app.settings.downloadMaxHeight.collectAsStateWithLifecycle(0)
    val seen = remember { activity.getSharedPreferences("clipboard-banner", Context.MODE_PRIVATE) }
    var smart by remember { mutableStateOf<SmartDownloadRequest?>(null) }
    var offered by remember { mutableStateOf<String?>(null) }

    fun handle(url: String) {
        val video = YouTubeVideo.parse(url)
        if (video != null) smart = SmartDownloadRequest(video, null) else onOpenBrowser(url)
    }

    LaunchedEffect(pending, active) {
        val url = pending ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect // Wait until the app is unlocked.
        IncomingLink.pending.value = null
        offered = null
        seen.edit().putString("last", url).apply() // The clipboard may hold the same link; do not ask twice.
        handle(url)
    }
    LaunchedEffect(focused, active, pasteWanted) {
        // Android only lets the focused app read the clipboard.
        if (!active || !focused) return@LaunchedEffect
        val url = readClipboardLink(activity)
        if (pasteWanted) {
            IncomingLink.pasteWanted.value = false
            if (url != null) { seen.edit().putString("last", url).apply(); handle(url) }
            else Toast.makeText(activity, if (ar) "الحافظة مفيهاش رابط" else "No link in the clipboard", Toast.LENGTH_SHORT).show()
        } else if (url != null && IncomingLink.looksLikeVideo(url) && url != seen.getString("last", null)) {
            offered = url
        }
    }

    smart?.let { request ->
        SmartDownloadDialog(ar, request, maxHeight, onClose = { smart = null }, onQueued = { smart = null; onOpenDownloads() })
    }

    val link = offered
    if (link != null && bannerAllowed && smart == null) {
        fun dismiss() { seen.edit().putString("last", link).apply(); offered = null }
        Row(
            Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)
                .fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(V2.Card).padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(if (ar) "لقينا رابط فيديو في الحافظة. حمّل؟" else "Video link in the clipboard. Download?", fontSize = 13.sp)
                Text(link, fontSize = 10.sp, color = V2.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(onClick = { dismiss(); handle(link) }) { Text(if (ar) "حمّل" else "Download") }
            TextButton(onClick = ::dismiss) { Text(if (ar) "لا" else "No", color = V2.TextDim) }
        }
    }
}

private fun readClipboardLink(context: Context): String? = runCatching {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return@runCatching null
    (0 until clip.itemCount).firstNotNullOfOrNull { IncomingLink.extract(clip.getItemAt(it).coerceToText(context)) }
}.getOrNull()
