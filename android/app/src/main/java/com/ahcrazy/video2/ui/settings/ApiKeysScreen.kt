package com.ahcrazy.video2.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.core.net.KeyStatus
import com.ahcrazy.video2.core.net.KeyTestResult
import com.ahcrazy.video2.core.net.KeyTestStore
import com.ahcrazy.video2.core.net.KeyTester
import com.ahcrazy.video2.data.AppSettings
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.data.dubbing.GeminiKeyMeta
import com.ahcrazy.video2.data.dubbing.GeminiTask
import com.ahcrazy.video2.ui.dubbing.dubMessage
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.glassSurface
import com.ahcrazy.video2.ui.theme.pressScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class KeyProvider(val id: String, val name: String, val link: String)
private val providers = AppSettings.apiKeyRows.map { (id, title, link) -> KeyProvider(id, title.removePrefix("مفتاح "), link) }
/** Reads a saved key and tests it against its own provider. */
internal class KeyTests(val readKey: (String) -> String?, val tester: KeyTester = KeyTester())

/** Short Arabic/English label for one test result. */
internal fun keyStatusLabel(ar: Boolean, s: KeyStatus) = when (s) {
    KeyStatus.VALID -> if (ar) "✓ شغّال" else "✓ Valid"
    KeyStatus.INVALID -> if (ar) "✗ مفتاح غلط أو منتهي" else "✗ Invalid key"
    KeyStatus.RATE_LIMITED -> if (ar) "⏳ شغّال بس مشغول (حد الاستخدام)" else "⏳ Valid, rate-limited"
    KeyStatus.ERROR -> if (ar) "⚠ ما اتأكدناش (مشكلة شبكة أو خادم)" else "⚠ Couldn't verify"
    KeyStatus.UNSUPPORTED -> if (ar) "— الاختبار مش متاح للمزود ده" else "— Test not available"
}

private val keyNotes = mapOf(
    "gemini2" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini3" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini4" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini5" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini6" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini7" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini8" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini9" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini10" to ("المفتاح ده بيشتغل تلقائي لما اللي قبله يوصل للحد اليومي في الدبلجة. لازم يكون من مشروع Google مختلف (من AI Studio > Create API key in new project)، لأن الحصة بتتحسب على المشروع مش على المفتاح." to "Used automatically in dubbing when the previous key reaches its daily limit. It must come from a different Google project (AI Studio > Create API key in new project), because quota is per project, not per key."),
    "gemini" to ("تقدر تضيف لحد 9 مفاتيح Gemini احتياطية (من مشاريع مختلفة). الدبلجة بتبدّل بينهم تلقائي لما واحد يوصل للحد، ولو كلهم خلصوا بتكمّل بـ Groq." to
        "You can add up to 9 backup Gemini keys (from different projects). Dubbing rotates between them at each limit and falls back to Groq when all are used up."),
    "groq" to ("بنستخدمه كاحتياطي أخير للدبلجة (Orpheus) لما كل مفاتيح Gemini تخلص حصتها. لازم تقبل شروط موديل Orpheus مرة من console.groq.com." to
        "Used as the last fallback for dubbing (Orpheus) when every Gemini key is out of quota. Accept the Orpheus model terms once at console.groq.com."),
    "deepgram" to ("رصيد مجاني 200 دولار بدون بطاقة" to "Free $200 credit, no card"),
    "assemblyai" to ("رصيد مجاني بدون بطاقة" to "Free credit, no card"),
)

internal class GeminiKeyChecks(val models: suspend () -> List<GeminiDubModel>, val speech: suspend () -> Unit)
private data class KeyTestNotice(val message: String, val ok: Boolean = false)

private fun keyTitle(ar: Boolean) = if (ar) "مفاتيح الـAPI" else "API keys"

@Composable
internal fun ApiKeysEntry(ar: Boolean, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 18.dp).pressScale().glassSurface(RoundedCornerShape(19.dp))
        .testTag("settings.apiKeys.open").clickable(role = Role.Button, onClick = onOpen).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Outlined.VpnKey, null, tint = V2.Accent)
        Column(Modifier.weight(1f)) {
            Text(keyTitle(ar), style = MaterialTheme.typography.titleMedium)
            Text(if (ar) "إدارة مفاتيح ${providers.size} مزوّد" else "Manage keys for ${providers.size} providers",
                color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
        }
        Icon(if (ar) Icons.Filled.ChevronLeft else Icons.Filled.ChevronRight, null, tint = V2.TextDim)
    }
}

/** Lists only provider names and whether a key is stored; a key is never read into a text field. */
@Composable
internal fun ApiKeysScreen(
    ar: Boolean, hasKey: (String) -> Boolean, saveKey: (String, String) -> Unit, deleteKey: (String) -> Unit,
    initialProvider: String? = null, geminiChecks: GeminiKeyChecks? = null, keyTests: KeyTests? = null, onBack: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    var query by remember { mutableStateOf("") }
    var provider by remember(initialProvider) { mutableStateOf(providers.firstOrNull { it.id == initialProvider }) }
    var saved by remember { mutableStateOf<Set<String>?>(null) }
    var readFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var writeFailed by remember { mutableStateOf(false) }
    val appCtx = LocalContext.current
    val store = remember { if (keyTests != null) KeyTestStore(appCtx) else null }
    val results = remember { mutableStateMapOf<String, KeyTestResult>() }
    var testingAll by remember { mutableStateOf(false) }
    var confirmClean by remember { mutableStateOf(false) }
    var cleanMsg by remember { mutableStateOf<String?>(null) }

    suspend fun testOne(id: String): KeyTestResult? {
        val tests = keyTests ?: return null
        return withContext(Dispatchers.IO) {
            val key = tests.readKey(id) ?: return@withContext null
            tests.tester.test(id, key)
        }?.also { results[id] = it; store?.save(id, it) }
    }

    LaunchedEffect(retry) {
        readFailed = false
        try {
            saved = withContext(Dispatchers.IO) { providers.mapNotNull { it.id.takeIf(hasKey) }.toSet() }
            store?.let { st -> saved?.forEach { id -> st.load(id)?.let { results.putIfAbsent(id, it) } } }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { readFailed = true }
    }

    fun back() {
        if (busy) return
        focus.clearFocus()
        if (provider == null) onBack() else { provider = null; status = null }
    }
    BackHandler { back() }

    val active = provider
    val stored = saved
    val term = query.trim()
    LaunchedEffect(term) { scroll.scrollToItem(0) }
    if (confirmClean) {
        val bad = (stored ?: emptySet()).filter { results[it]?.removable == true }
        val names = bad.joinToString("، ") { id -> providers.firstOrNull { it.id == id }?.name ?: id }
        AlertDialog(onDismissRequest = { confirmClean = false },
            title = { Text(if (ar) "تمسح ${bad.size} مفتاح غلط؟" else "Remove ${bad.size} invalid keys?") },
            text = { Text(if (ar) "المزودين: $names\nهيتمسحوا من كادر بس، مش من حسابك عند المزود. المفاتيح المشغولة أو اللي ما اتأكدناش منها مش هتتمسح."
                else "Providers: $names\nThey are removed from Kadr only. Rate-limited or unverified keys are kept.") },
            confirmButton = { TextButton(onClick = {
                confirmClean = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { bad.forEach(deleteKey) }
                        bad.forEach { results.remove(it); store?.clear(it) }
                        saved = (saved ?: emptySet()) - bad.toSet()
                        cleanMsg = if (ar) "اتمسح ${bad.size} مفتاح" else "Removed ${bad.size} keys"
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { cleanMsg = if (ar) "ما قدرناش نمسح" else "Couldn't remove" }
                }
            }) { Text(if (ar) "امسح" else "Remove") } },
            dismissButton = { TextButton(onClick = { confirmClean = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp).testTag("settings.apiKeys.screen")) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::back, enabled = !busy, modifier = Modifier.testTag("settings.apiKeys.back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, if (ar) "رجوع" else "Back")
            }
            Text(active?.name ?: keyTitle(ar), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        }
        when {
            readFailed -> {
                Text(if (ar) "ما قدرناش نفتح تخزين المفاتيح المشفّر. ما اتغيّرش أي مفتاح." else
                    "Couldn't open encrypted key storage. No key was changed.", color = V2.Danger)
                TextButton(onClick = { retry++ }) { Text(if (ar) "جرّب تاني" else "Retry") }
            }
            stored == null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(16.dp).size(28.dp))
            active != null -> key(active.id) {
                KeyEditor(ar, active, active.id in stored, busy, status, writeFailed,
                    checks = geminiChecks.takeIf { active.id == "gemini" }, result = results[active.id],
                    onTest = if (keyTests == null) null else ({ testOne(active.id); Unit }), onChange = { newKey ->
                    if (!busy) {
                        busy = true
                        status = null
                        writeFailed = false
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    if (newKey == null) deleteKey(active.id) else saveKey(active.id, newKey)
                                }
                                results.remove(active.id); store?.clear(active.id)
                                saved = if (newKey == null) stored - active.id else stored + active.id
                                status = if (newKey == null) {
                                    if (ar) "المفتاح اتمسح من الجهاز" else "Key removed from this device"
                                } else if (ar) "المفتاح اتحفظ على الجهاز" else "Key saved on this device"
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) {
                                writeFailed = true
                                status = if (ar) "ما قدرناش نحفظ التغيير" else "Couldn't save the change"
                            } finally { busy = false }
                        }
                    }
                })
            }
            else -> {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("settings.apiKeys.search"),
                    label = { Text(if (ar) "ابحث باسم المزود" else "Find a provider") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, singleLine = true, shape = RoundedCornerShape(18.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
                val matches = remember(term) { providers.filter { it.name.contains(term, true) || it.id.contains(term, true) } }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll, contentPadding = PaddingValues(vertical = 10.dp)) {
                    if (term.isEmpty()) item("privacy") {
                        Text(if (ar) "المفاتيح محفوظة مشفّرة على الجهاز. «محفوظ» مش معناه إن المفتاح اتفحص." else
                            "Keys are encrypted on this device. “Saved” doesn't mean a key was validated.",
                            Modifier.padding(bottom = 10.dp), color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
                    }
                    if (term.isEmpty() && keyTests != null && stored.isNotEmpty()) item("test-all") {
                        Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = {
                                testingAll = true; cleanMsg = null
                                scope.launch {
                                    try { stored.toList().forEach { testOne(it) } } finally { testingAll = false }
                                }
                            }, enabled = !testingAll && !busy, modifier = Modifier.fillMaxWidth().testTag("settings.apiKeys.testAll")) {
                                Text(if (ar) "اختبر كل المفاتيح (${stored.size})" else "Test all keys (${stored.size})")
                            }
                            if (testingAll) LinearProgressIndicator(Modifier.fillMaxWidth())
                            val bad = stored.filter { results[it]?.removable == true }
                            if (bad.isNotEmpty() && !testingAll) OutlinedButton(onClick = { confirmClean = true },
                                modifier = Modifier.fillMaxWidth().testTag("settings.apiKeys.clean")) {
                                Text(if (ar) "امسح المفاتيح الغلط (${bad.size})" else "Remove invalid keys (${bad.size})", color = V2.Danger)
                            }
                            cleanMsg?.let { Text(it, color = V2.Mint, style = MaterialTheme.typography.bodySmall) }
                            Text(if (ar) "المفتاح المشغول (حد الاستخدام) بيفضل محفوظ لأنه سليم. الأخطاء المؤقتة أو المزودين اللي ملهمش اختبار بيفضلوا كمان."
                                else "Rate-limited keys stay (they are valid). Network errors and providers without a test also stay.",
                                color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (matches.isEmpty()) item("no-match") {
                        Text(if (ar) "مفيش مزود بالاسم ده" else "No matching provider", Modifier.padding(vertical = 14.dp), color = V2.TextDim)
                    }
                    items(matches, key = { it.id }) { selected ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).pressScale(.985f).testTag("settings.apiKeys.provider.${selected.id}")
                            .clickable(role = Role.Button) { focus.clearFocus(); provider = selected; status = null }
                            .padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(selected.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            val r = results[selected.id]
                            if (selected.id in stored) Text(if (r != null) keyStatusLabel(ar, r.status) else if (ar) "محفوظ" else "Saved",
                                color = if (r?.status == KeyStatus.INVALID) V2.Danger else V2.Mint, style = MaterialTheme.typography.labelMedium)
                            Icon(if (ar) Icons.Filled.ChevronLeft else Icons.Filled.ChevronRight, null, tint = V2.TextDim)
                        }
                        HorizontalDivider(color = V2.Divider)
                    }
                }
            }
        }
    }
}

private fun slotName(id: String) = if (id == "gemini") "Gemini 1" else "Gemini ${id.removePrefix("gemini")}"

@Composable
private fun KeyEditor(ar: Boolean, provider: KeyProvider, saved: Boolean, busy: Boolean, status: String?, writeFailed: Boolean,
                      checks: GeminiKeyChecks?, result: KeyTestResult?, onTest: (suspend () -> Unit)?, onChange: (String?) -> Unit) {
    val focus = LocalFocusManager.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    // Keep drafts in memory only, and never prefill with the key from encrypted storage.
    var draft by remember { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf(false) }
    var linkFailed by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var testNotice by remember { mutableStateOf<KeyTestNotice?>(null) }
    var confirmSpeech by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    val locked = busy || checking || testing
    val isGeminiKey = provider.id in AppSettings.geminiSlots
    val appContext = LocalContext.current
    val keyMeta = remember { GeminiKeyMeta(appContext) }
    var note by remember(provider.id) { mutableStateOf(if (isGeminiKey) keyMeta.label(provider.id) else "") }
    fun save() {
        if (draft.isBlank() || locked) return
        val key = draft.trim()
        draft = ""
        testNotice = null
        focus.clearFocus()
        onChange(key)
    }
    fun runCheck(speech: Boolean) {
        val client = checks ?: return
        if (!saved || busy || checking || draft.isNotBlank()) return
        focus.clearFocus()
        checking = true
        testNotice = null
        scope.launch {
            try {
                testNotice = if (speech) {
                    client.speech()
                    KeyTestNotice(if (ar) "اختبار الصوت نجح: Gemini ولّد العيّنة. ده مش ضمان لحصة الفيديو بالكامل."
                        else "Speech test passed. Gemini generated the sample; this doesn't guarantee quota for the whole video.", true)
                } else {
                    val missing = client.models()
                    if (missing.isEmpty()) KeyTestNotice(if (ar) "المفتاح صالح: Google قبلته وموديلات الدبلجة ظاهرة. حصة التوليد لسه ما اتفحصتش."
                        else "Key valid: Google accepted it and the dubbing models are visible. Generation quota hasn't been tested.", true)
                    else {
                        val names = missing.joinToString(", ") { "\u2066${it.id}\u2069" }
                        val accepted = missing.size < GeminiDubModel.entries.size
                        val result = if (ar) "موديلات مش متاحة للمشروع: $names" else "Models unavailable to this project: $names"
                        val prefix = if (!accepted) "" else if (ar) "Google قبلت المفتاح. الإتاحة مش ضمان لحصة التوليد.\n" else
                            "Google accepted the key. Model visibility doesn't guarantee generation quota.\n"
                        KeyTestNotice(prefix + result, GeminiTask.entries.none { it.primary in missing })
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { testNotice = KeyTestNotice(e.dubMessage(ar)) }
            finally { checking = false }
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (saved) (if (ar) "فيه مفتاح محفوظ. لو عايز تستبدله، الصق المفتاح الجديد." else "A key is saved. Paste a new one to replace it.")
            else if (ar) "الصق المفتاح بتاعك من صفحة المزود." else "Paste your key from the provider's site.",
            color = V2.TextDim, style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth().testTag("settings.apiKeys.input"),
            enabled = !locked, label = { Text(if (ar) "المفتاح الجديد" else "New key") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }))
        TextButton(onClick = { linkFailed = runCatching { uri.openUri(provider.link) }.isFailure }) {
            Text(if (ar) "احصل على مفتاح مجاني ↗" else "Get a free key ↗")
        }
        keyNotes[provider.id]?.let { Text(if (ar) it.first else it.second, color = V2.TextDim, style = MaterialTheme.typography.bodySmall) }
        if (isGeminiKey && saved) OutlinedTextField(note, { note = it.take(GeminiKeyMeta.MAX_LABEL); keyMeta.setLabel(provider.id, note) },
            Modifier.fillMaxWidth().testTag("settings.apiKeys.label"), singleLine = true,
            label = { Text(if (ar) "ملاحظة للمفتاح (مثلاً: حساب A)" else "Key note (e.g. Account A)") })
        Button(onClick = ::save, enabled = draft.isNotBlank() && !locked,
            modifier = Modifier.fillMaxWidth().testTag("settings.apiKeys.save")) { Text(if (ar) "حفظ المفتاح" else "Save key") }
        if (saved && checks != null) {
            Text(if (ar) "اختبار المفتاح المحفوظ بيسأل Google عن الموديلات، من غير توليد أو إرسال فيديو أو ترجمة."
                else "The saved-key test checks model access at Google without generating audio or sending media or subtitles.",
                color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { runCheck(false) }, enabled = !locked && draft.isBlank(),
                modifier = Modifier.fillMaxWidth().testTag("settings.apiKeys.testGemini")) {
                Text(if (ar) "اختبر المفتاح المحفوظ" else "Test saved key")
            }
            TextButton(onClick = { confirmSpeech = true }, enabled = !locked && draft.isBlank(),
                modifier = Modifier.fillMaxWidth().testTag("settings.apiKeys.testGeminiSpeech")) {
                Text(if (ar) "اختبر موديل الصوت الأساسي" else "Test the primary speech model")
            }
            if (checking) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (ar) "بنتحقق مع Google…" else "Checking with Google…", style = MaterialTheme.typography.bodySmall)
            }
            testNotice?.let {
                Text(it.message, color = if (it.ok) V2.Mint else V2.Danger, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("settings.apiKeys.testResult").semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (saved && onTest != null) {
            OutlinedButton(onClick = { testing = true; scope.launch { try { onTest() } finally { testing = false } } }, enabled = !locked && draft.isBlank(),
                modifier = Modifier.fillMaxWidth().testTag("settings.apiKeys.test")) {
                Text(if (ar) "اختبر المفتاح (طلب صغير حقيقي)" else "Test key (tiny real request)")
            }
            if (testing) LinearProgressIndicator(Modifier.fillMaxWidth())
            result?.let { r ->
                Text(keyStatusLabel(ar, r.status), color = if (r.status == KeyStatus.VALID || r.status == KeyStatus.RATE_LIMITED) V2.Mint else V2.Danger,
                    modifier = Modifier.testTag("settings.apiKeys.status").semantics { liveRegion = LiveRegionMode.Polite })
                if (isGeminiKey && r.status != KeyStatus.INVALID) {
                    val others = remember(r) {
                        val tests = KeyTestStore(appContext)
                        AppSettings.geminiSlots.filter { it != provider.id }.mapNotNull { id ->
                            tests.load(id)?.project?.let { id to it }
                        }
                    }
                    val same = r.project?.let { p -> others.filter { it.second == p }.map { slotName(it.first) } }.orEmpty()
                    Text(when {
                        r.project == null -> if (ar) "مشروع Google: غير معروف (جوجل ما كشفش رقم المشروع ولا اسمه ولا إيميلك)"
                            else "Google project: unknown (Google didn't reveal the project number; it never reveals a name or email)"
                        else -> if (ar) "رقم مشروع Google: \u2066${r.project}\u2069 (الرقم بس، مش اسم المشروع ولا الإيميل)"
                            else "Google project number: ${r.project} (number only; the API doesn't reveal the project name or email)"
                    }, color = V2.TextDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("settings.apiKeys.project"))
                    if (same.isNotEmpty()) Text(if (ar) "تحذير: نفس المشروع مع ${same.joinToString("، ")}. المفاتيح دي بتشارك نفس الحصة، فمش هتزوّد السرعة ولا الحد اليومي."
                        else "Warning: same project as ${same.joinToString(", ")}. These keys share one quota, so they won't add speed or a bigger daily limit.",
                        color = V2.Gold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("settings.apiKeys.sharedProject"))
                }
                if (r.models.isNotEmpty()) {
                    Text(if (ar) "الموديلات الشغالة بالمفتاح ده:" else "Models that work with this key:", style = MaterialTheme.typography.bodyMedium)
                    r.models.forEach { Text("• \u2066$it\u2069", color = V2.TextDim, style = MaterialTheme.typography.bodySmall) }
                } else if (r.status == KeyStatus.VALID) Text(if (ar) "المفتاح سليم بس مفيش قايمة موديلات متاحة." else "Key is valid; no model list available.",
                    color = V2.TextDim, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (saved) OutlinedButton(onClick = { focus.clearFocus(); confirmRemove = true }, enabled = !locked,
            modifier = Modifier.fillMaxWidth()) { Text(if (ar) "إزالة المفتاح المحفوظ" else "Remove saved key") }
        if (linkFailed) Text(if (ar) "ما قدرناش نفتح الصفحة" else "Couldn't open the provider's page", color = V2.Danger)
        status?.let { Text(it, color = if (writeFailed) V2.Danger else V2.Mint, style = MaterialTheme.typography.bodySmall) }
    }
    if (confirmSpeech) AlertDialog(onDismissRequest = { confirmSpeech = false },
        title = { Text(if (ar) "تجربة توليد الصوت؟" else "Test speech generation?") },
        text = { Text(if (ar) "كادر هيبعت جملة اختبار ثابتة بس. ده طلب توليد واحد، ممكن يتحسب من الحصة أو يتفوْتر حسب مشروعك. مفيش فيديو أو ترجمة بتتبعت."
            else "Kadr sends one built-in test sentence, not your video or subtitles. This generation request may use quota or incur a charge on your project.") },
        confirmButton = { TextButton(onClick = { confirmSpeech = false; runCheck(true) }) { Text(if (ar) "اختبر الصوت" else "Test speech") } },
        dismissButton = { TextButton(onClick = { confirmSpeech = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
    if (confirmRemove) AlertDialog(onDismissRequest = { confirmRemove = false },
        title = { Text(if (ar) "تمسح المفتاح؟" else "Remove key?") },
        text = { Text(if (ar) "هيتمسح من كادر بس، مش من حسابك عند المزود." else "This removes it from Kadr, not from your provider account.") },
        confirmButton = { TextButton(onClick = { confirmRemove = false; testNotice = null; onChange(null) }) { Text(if (ar) "إزالة" else "Remove") } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
}
