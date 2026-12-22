package com.ahcrazy.video2.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import com.ahcrazy.video2.data.backup.KnowledgeBackup
import com.ahcrazy.video2.ui.theme.V2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/** Save / restore of the glossary, series memory and the other learned data (Google Drive works from the file picker). */
@Composable
internal fun KnowledgeBackupButtons(ar: Boolean) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    val failed = if (ar) "ما قدرناش نكمل. اتأكد إن الملف ملف قواميس من التطبيق." else "Couldn't finish. Make sure the file is an app dictionaries backup."
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            message = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(KnowledgeBackup.export(context)) } }
            }.fold({ if (ar) "اتحفظ." else "Saved." }, { failed })
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            message = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            require(out.size() <= KnowledgeBackup.MAX_BYTES)
                        }
                        KnowledgeBackup.restore(context, out.toByteArray())
                    }
                }
            }.fold({ if (ar) "اترجعت القواميس والذاكرة." else "Dictionaries and memory restored." }, { failed })
        }
    }
    Text(if (ar) "القواميس وذاكرة المسلسلات (القاموس، النطق، الأسماء والأصوات، تعديلاتك، بطاقات المراجعة). تقدر تحفظها على Google Drive. الاسترجاع بيستبدل الموجود بنفس الاسم."
        else "Dictionaries and series memory (glossary, pronunciation, names and voices, your edits, review cards). You can save to Google Drive. Restoring replaces data of the same name.",
        color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { save.launch("Kadr-Dictionaries-${LocalDate.now()}.json") }, modifier = Modifier.fillMaxWidth().testTag("library.backup.knowledge.save")) {
        Text(if (ar) "احفظ القواميس والذاكرة" else "Back up dictionaries & memory")
    }
    OutlinedButton(onClick = { restore.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth().testTag("library.backup.knowledge.restore")) {
        Text(if (ar) "استرجع القواميس والذاكرة" else "Restore dictionaries & memory")
    }
    message?.let { Text(it, color = V2.Text) }
}
