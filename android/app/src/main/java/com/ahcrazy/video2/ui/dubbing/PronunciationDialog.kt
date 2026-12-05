package com.ahcrazy.video2.ui.dubbing

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.core.dubbing.Pronunciation
import com.ahcrazy.video2.core.util.Glossary
import com.ahcrazy.video2.ui.theme.V2

/** A button that opens the user's pronunciation list for dubbing (names and terms the voice gets wrong). */
@Composable
internal fun PronunciationButton(ar: Boolean, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(if (ar) "قاموس النطق (الأسماء والمصطلحات)" else "Pronunciation list (names and terms)")
    }
    if (open) PronunciationDialog(ar) { open = false }
}

@Composable
private fun PronunciationDialog(ar: Boolean, onDismiss: () -> Unit) {
    val prefs = LocalContext.current.applicationContext.getSharedPreferences("dub-pron", Context.MODE_PRIVATE)
    var text by remember { mutableStateOf(prefs.getString("text", "").orEmpty()) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (ar) "قاموس النطق" else "Pronunciation list") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (ar) "سطر لكل كلمة: الكلمة = طريقة كتابتها زي ما تتنطق. بيتطبق على الصوت بس، والترجمة المحفوظة ما بتتغيرش. بيشتغل مع كل أصوات الدبلجة."
                    else "One per line: word = how it should be written to be spoken. Only the voice text changes; saved subtitles stay as they are. Works with every dubbing voice.",
                    fontSize = 12.sp, color = V2.TextDim)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp), minLines = 5, maxLines = 10,
                    placeholder = { Text("Hogwarts = هوجوورتس\nNetflix = نتفليكس") })
                Text(if (ar) "${Glossary.parse(text).size} مدخل صالح" else "${Glossary.parse(text).size} valid entries",
                    fontSize = 11.sp, color = V2.TextDim, modifier = Modifier.padding(top = 4.dp))
            }
        },
        confirmButton = { TextButton(onClick = {
            prefs.edit().putString("text", text).apply()
            Pronunciation.load(text)
            onDismiss()
        }) { Text(if (ar) "حفظ" else "Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (ar) "إلغاء" else "Cancel") } })
}
