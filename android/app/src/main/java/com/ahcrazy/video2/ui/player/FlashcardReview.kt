package com.ahcrazy.video2.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.core.util.Flashcard
import com.ahcrazy.video2.core.util.Flashcards
import com.ahcrazy.video2.data.FlashcardStore
import com.ahcrazy.video2.ui.theme.V2

/** Review of the cards that are due: see the line, reveal its meaning, then say whether you knew it. */
@Composable
internal fun FlashcardReview(store: FlashcardStore, ar: Boolean, onDismiss: () -> Unit) {
    var all by remember { mutableStateOf(store.load()) }
    val queue = remember { mutableStateOf(Flashcards.due(all, System.currentTimeMillis()).map { it.id }) }
    var shown by remember { mutableStateOf(false) }
    val current: Flashcard? = queue.value.firstOrNull()?.let { id -> all.firstOrNull { it.id == id } }
    fun answer(card: Flashcard, correct: Boolean) {
        all = all.map { if (it.id == card.id) Flashcards.answer(it, correct, System.currentTimeMillis()) else it }
        store.save(all)
        // A card you missed comes back at the end of this session once more.
        queue.value = queue.value.drop(1) + (if (correct) emptyList() else listOf(card.id))
        shown = false
    }
    AlertDialog(onDismissRequest = onDismiss, containerColor = V2.Card,
        title = { Text(if (ar) "🃏 مراجعة الكروت" else "🃏 Review cards") },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (ar) "تم" else "Done", color = V2.Mint) } },
        text = {
            if (current == null) {
                Text(if (all.isEmpty()) (if (ar) "مفيش كروت لسه. من أدوات المشغل احفظ السطر الحالي ككارت." else "No cards yet. Save the current line from the player tools.")
                    else (if (ar) "خلصت كروت النهارده. هتظهر تاني في مواعيدها." else "All done for now. Cards come back when due."), color = V2.TextDim)
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text((if (ar) "متبقي: " else "Left: ") + queue.value.size, fontSize = 11.sp, color = V2.TextDim)
                Text(current.front, fontSize = 17.sp)
                if (shown) {
                    Text(current.back, fontSize = 15.sp, color = V2.Mint)
                    Text(current.source, fontSize = 11.sp, color = V2.TextDim)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { answer(current, false) }, modifier = Modifier.weight(1f)) { Text(if (ar) "ما عرفتهاش" else "Missed", color = V2.Danger) }
                        OutlinedButton(onClick = { answer(current, true) }, modifier = Modifier.weight(1f)) { Text(if (ar) "عرفتها" else "Knew it", color = V2.Mint) }
                    }
                } else OutlinedButton(onClick = { shown = true }, modifier = Modifier.fillMaxWidth()) { Text(if (ar) "أظهر المعنى" else "Show meaning") }
            }
        })
}
