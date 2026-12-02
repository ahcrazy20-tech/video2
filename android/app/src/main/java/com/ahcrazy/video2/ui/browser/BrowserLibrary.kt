package com.ahcrazy.video2.ui.browser

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.ui.theme.V2
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

internal data class SiteEntry(val url: String, val title: String, val time: Long)

private const val HISTORY_LIMIT = 600

/** Visited pages and bookmarks. App-private; only top-level page addresses (never media/token links) are kept. */
internal class BrowserLibrary(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("browser-library", Context.MODE_PRIVATE)
    val history = mutableStateListOf<SiteEntry>().also { it.addAll(read("history")) }
    val bookmarks = mutableStateListOf<SiteEntry>().also { it.addAll(read("bookmarks")) }

    private fun read(key: String): List<SiteEntry> = runCatching {
        val arr = JSONArray(prefs.getString(key, "[]"))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = savedBrowserPage(o.optString("url")).ifEmpty { return@mapNotNull null }
            SiteEntry(url, o.optString("title").take(200), o.optLong("time"))
        }
    }.getOrDefault(emptyList())

    private fun write(key: String, list: List<SiteEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("url", it.url).put("title", it.title).put("time", it.time)) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    /** One entry per address, newest first; reopening the same page just refreshes its time and title. */
    fun visit(rawUrl: String, title: String) {
        val url = savedBrowserPage(rawUrl).ifEmpty { return }
        val clean = title.takeUnless { it.isBlank() || it == "تبويب جديد" } ?: url
        if (history.firstOrNull()?.let { it.url == url && it.title == clean } == true) return
        history.removeAll { it.url == url }
        history.add(0, SiteEntry(url, clean, System.currentTimeMillis()))
        while (history.size > HISTORY_LIMIT) history.removeAt(history.lastIndex)
        write("history", history)
    }

    fun removeHistory(entry: SiteEntry) { history.remove(entry); write("history", history) }
    fun clearHistory() { history.clear(); write("history", history) }
    fun isBookmarked(url: String) = bookmarks.any { it.url == savedBrowserPage(url) && it.url.isNotEmpty() }
    fun toggleBookmark(rawUrl: String, title: String): Boolean {
        val url = savedBrowserPage(rawUrl).ifEmpty { return false }
        val added = if (bookmarks.removeAll { it.url == url }) false else {
            bookmarks.add(0, SiteEntry(url, title.ifBlank { url }, System.currentTimeMillis())); true
        }
        write("bookmarks", bookmarks)
        return added
    }
    fun removeBookmark(entry: SiteEntry) { bookmarks.remove(entry); write("bookmarks", bookmarks) }
}

private fun host(url: String) = runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull().orEmpty().ifEmpty { url }
private fun dayStart(time: Long) = Calendar.getInstance().apply { timeInMillis = time; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
private fun dayLabel(ar: Boolean, time: Long): String {
    val days = ((dayStart(System.currentTimeMillis()) - dayStart(time)) / 86_400_000L).toInt()
    return when {
        days <= 0 -> if (ar) "النهاردة" else "Today"
        days == 1 -> if (ar) "امبارح" else "Yesterday"
        days < 7 -> if (ar) "آخر أسبوع" else "This week"
        else -> if (ar) "أقدم" else "Older"
    }
}

@Composable
private fun SiteRow(entry: SiteEntry, onOpen: () -> Unit, onRemove: () -> Unit, removeLabel: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(V2.Card)
        .clickable(onClick = onOpen).padding(start = 10.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        SiteBadge(entry.url, 38)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                style = androidx.compose.ui.text.TextStyle(textDirection = TextDirection.Content))
            Text(host(entry.url), fontSize = 11.sp, color = V2.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = androidx.compose.ui.text.TextStyle(textDirection = TextDirection.Ltr))
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, removeLabel, tint = V2.TextDim, modifier = Modifier.size(18.dp)) }
    }
}

/** Letter avatar tinted by host, so rows are scannable without downloading favicons. */
@Composable
internal fun SiteBadge(url: String, size: Int) {
    val h = host(url)
    val palette = listOf(V2.Mint, V2.Sky, V2.Gold, V2.Accent, Color(0xFFC7A8FF), Color(0xFFFF9EC7))
    val c = palette[(h.hashCode() and 0x7fffffff) % palette.size]
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size / 3).dp)).background(c.copy(alpha = .18f)), contentAlignment = Alignment.Center) {
        Text(h.firstOrNull()?.uppercase() ?: "•", color = c, fontWeight = FontWeight.Bold, fontSize = (size * 0.42).sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistorySheet(ar: Boolean, library: BrowserLibrary, onOpen: (String) -> Unit, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val items = library.history.filter { query.isBlank() || it.title.contains(query, true) || it.url.contains(query, true) }
    ModalBottomSheet(onDismissRequest = onClose, containerColor = V2.Bg) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.History, null, tint = V2.Mint)
                Spacer(Modifier.width(8.dp))
                Text(if (ar) "السجل" else "History", fontWeight = FontWeight.Bold, fontSize = 19.sp, modifier = Modifier.weight(1f))
                if (library.history.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text(if (ar) "مسح الكل" else "Clear all", color = V2.Accent) }
            }
            OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                placeholder = { Text(if (ar) "ابحث في السجل" else "Search history") }, leadingIcon = { Icon(Icons.Filled.Search, null) },
                shape = RoundedCornerShape(18.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = V2.CardSoft, unfocusedContainerColor = V2.Card, unfocusedBorderColor = V2.Outline))
            if (items.isEmpty()) {
                Text(if (library.history.isEmpty()) (if (ar) "لسه مفيش صفحات اتفتحت." else "No pages visited yet.") else (if (ar) "مفيش نتيجة." else "No matches."),
                    color = V2.TextDim, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(28.dp))
            } else LazyColumn(Modifier.heightIn(max = 520.dp)) {
                var last = ""
                items.forEach { e ->
                    val label = dayLabel(ar, e.time)
                    if (label != last) { last = label; item(key = "h$label") { Text(label, color = V2.Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)) } }
                    item(key = e.url) { SiteRow(e, { onOpen(e.url) }, { library.removeHistory(e) }, if (ar) "احذف" else "Remove") }
                }
            }
        }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text(if (ar) "مسح السجل؟" else "Clear history?") },
        text = { Text(if (ar) "هيتمسح سجل الصفحات اللي فتحتها في المتصفح. العلامات والتحميلات مش هتتأثر." else "Visited pages will be removed. Bookmarks and downloads are untouched.") },
        confirmButton = { TextButton(onClick = { library.clearHistory(); confirmClear = false }) { Text(if (ar) "امسح" else "Clear", color = V2.Accent) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookmarksSheet(ar: Boolean, library: BrowserLibrary, onOpen: (String) -> Unit, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, containerColor = V2.Bg) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Star, null, tint = V2.Gold)
                Spacer(Modifier.width(8.dp))
                Text(if (ar) "العلامات المفضلة" else "Bookmarks", fontWeight = FontWeight.Bold, fontSize = 19.sp)
            }
            if (library.bookmarks.isEmpty()) Text(if (ar) "اضغط النجمة في أي صفحة عشان تحفظها هنا." else "Tap the star on any page to save it here.",
                color = V2.TextDim, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(28.dp))
            else LazyColumn(Modifier.heightIn(max = 520.dp).padding(top = 6.dp)) {
                items(library.bookmarks.toList(), key = { it.url }) { e -> SiteRow(e, { onOpen(e.url) }, { library.removeBookmark(e) }, if (ar) "احذف" else "Remove") }
            }
        }
    }
}

private data class QuickSite(val name: String, val url: String, val tint: Color)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserHome(ar: Boolean, library: BrowserLibrary, onOpen: (String) -> Unit, onDirect: () -> Unit,
                         onHistory: () -> Unit, onBookmarks: () -> Unit) {
    val quick = listOf(QuickSite("Google", "https://www.google.com/", V2.Sky), QuickSite("YouTube", "https://m.youtube.com/", V2.Accent),
        QuickSite("Facebook", "https://m.facebook.com/", V2.Sky), QuickSite("Wikipedia", "https://ar.wikipedia.org/", V2.TextDim),
        QuickSite("TikTok", "https://www.tiktok.com/", V2.Mint), QuickSite("Vimeo", "https://vimeo.com/", V2.Gold),
        QuickSite("Dailymotion", "https://www.dailymotion.com/", V2.Sky), QuickSite("Archive", "https://archive.org/", V2.Gold))
    LazyColumn(Modifier.fillMaxSize().background(V2.Bg).testTagCompat("browser.start"), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Surface(shape = RoundedCornerShape(25.dp), color = V2.CardSoft) { Icon(Icons.Filled.Explore, null, Modifier.padding(16.dp).size(38.dp), tint = V2.Mint) }
                Text(if (ar) "متصفح كادر" else "Kadr Browser", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 8.dp))
                Text(if (ar) "افتح صفحة وشغّل الفيديو، وبعدها اضغط «الالتقاط» عشان تشوف المصادر المتاحة." else "Open a page and play the video, then tap Capture to see available sources.",
                    color = V2.TextDim, textAlign = TextAlign.Center, fontSize = 13.sp)
            }
        }
        item {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                quick.forEach { s ->
                    Column(Modifier.width(76.dp).clip(RoundedCornerShape(16.dp)).clickable { onOpen(s.url) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(52.dp).clip(RoundedCornerShape(17.dp)).background(s.tint.copy(alpha = .16f)), contentAlignment = Alignment.Center) {
                            Text(s.name.first().toString(), color = s.tint, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                        }
                        Text(s.name, fontSize = 11.sp, maxLines = 1, color = V2.TextDim, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = onBookmarks, Modifier.weight(1f)) { Icon(Icons.Filled.Star, null, Modifier.size(18.dp), tint = V2.Gold); Spacer(Modifier.width(6.dp)); Text(if (ar) "المفضلة" else "Bookmarks") }
                FilledTonalButton(onClick = onHistory, Modifier.weight(1f)) { Icon(Icons.Filled.History, null, Modifier.size(18.dp), tint = V2.Mint); Spacer(Modifier.width(6.dp)); Text(if (ar) "السجل" else "History") }
            }
        }
        if (library.bookmarks.isNotEmpty()) {
            item { Text(if (ar) "المفضلة" else "Bookmarks", color = V2.Gold, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.fillMaxWidth()) }
            items(library.bookmarks.take(4), key = { "b" + it.url }) { e -> SiteRow(e, { onOpen(e.url) }, { library.removeBookmark(e) }, if (ar) "احذف" else "Remove") }
        }
        if (library.history.isNotEmpty()) {
            item { Text(if (ar) "آخر ما فتحته" else "Recent", color = V2.Mint, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.fillMaxWidth()) }
            items(library.history.take(5), key = { "r" + it.url }) { e -> SiteRow(e, { onOpen(e.url) }, { library.removeHistory(e) }, if (ar) "احذف" else "Remove") }
        }
        item { TextButton(onClick = onDirect, modifier = Modifier.testTagCompat("browser.start.direct")) { Text(if (ar) "عندي رابط تحميل مباشر" else "I have a direct download URL") } }
    }
}

private fun Modifier.testTagCompat(tag: String) = testTag(tag)
