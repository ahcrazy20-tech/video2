package com.ahcrazy.video2.ui.browser

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.core.media.FindInPage
import com.ahcrazy.video2.ui.theme.V2

/** Find in page: a row under the toolbar with the query, "3 / 14", previous / next and close. */
@Composable
internal fun BrowserFindBar(ar: Boolean, tab: BrowserTab) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = tab.findQuery, onValueChange = tab::find,
            placeholder = { Text(if (ar) "بحث في الصفحة" else "Find in page", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            modifier = Modifier.weight(1f).focusRequester(focus).testTag("browser.find"),
            shape = RoundedCornerShape(21.dp),
            textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.ContentOrLtr),
            colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = V2.CardSoft, unfocusedContainerColor = V2.Card,
                unfocusedBorderColor = V2.Outline),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { tab.findStep(true) })
        )
        Text(FindInPage.label(tab.findActive, tab.findTotal, tab.findQuery, ar), color = V2.TextDim,
            style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(horizontal = 6.dp))
        IconButton(onClick = { tab.findStep(false) }, enabled = tab.findTotal > 1) {
            Icon(Icons.Filled.KeyboardArrowUp, if (ar) "النتيجة اللي قبلها" else "Previous match")
        }
        IconButton(onClick = { tab.findStep(true) }, enabled = tab.findTotal > 1) {
            Icon(Icons.Filled.KeyboardArrowDown, if (ar) "النتيجة اللي بعدها" else "Next match")
        }
        IconButton(onClick = tab::closeFind, modifier = Modifier.testTag("browser.find.close")) {
            Icon(Icons.Filled.Close, if (ar) "قفل البحث" else "Close find")
        }
    }
}
