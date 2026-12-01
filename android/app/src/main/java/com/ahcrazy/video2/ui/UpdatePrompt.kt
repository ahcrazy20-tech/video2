package com.ahcrazy.video2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.data.AppUpdater
import com.ahcrazy.video2.data.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Checks for a newer release once when the app opens and offers to download and install it. Silent when offline or up to date. */
@Composable
fun UpdatePrompt(ar: Boolean) {
    val ctx = LocalContext.current
    val updater = remember { AppUpdater(ctx) }
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<UpdateInfo?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        info = withContext(Dispatchers.IO) { runCatching { updater.check() }.getOrNull() }
    }
    val found = info ?: return
    AlertDialog(
        onDismissRequest = { if (progress == null) info = null },
        title = { Text(if (ar) "فيه تحديث جديد" else "Update available") },
        text = {
            Column {
                Text((if (ar) "إصدار ${found.versionName} جاهز للتنزيل." else "${found.versionName} is ready to download."))
                note?.let { Text(it, modifier = Modifier.padding(top = 8.dp)) }
                progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = progress == null, onClick = {
                progress = 0f
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { updater.download(found) { p -> progress = p } } }
                    progress = null
                    r.onSuccess { f ->
                        if (updater.install(f)) info = null
                        else note = if (ar) "اسمح بالتثبيت من التطبيق ده، وبعدين دوس تحديث تاني" else "Allow installs from this app, then tap Update again"
                    }.onFailure { note = it.message }
                }
            }) { Text(if (ar) "حدّث الآن" else "Update now") }
        },
        dismissButton = { TextButton(enabled = progress == null, onClick = { info = null }) { Text(if (ar) "لاحقًا" else "Later") } }
    )
}
