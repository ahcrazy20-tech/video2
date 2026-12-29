package com.ahcrazy.video2.ui.settings

import com.ahcrazy.video2.BuildConfig
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahcrazy.video2.app
import com.ahcrazy.video2.core.model.RefinerProvider
import com.ahcrazy.video2.core.model.STTProvider
import com.ahcrazy.video2.core.model.TranslatorProvider
import com.ahcrazy.video2.core.util.L10n
import com.ahcrazy.video2.data.dubbing.GeminiDubApi
import com.ahcrazy.video2.data.dubbing.loadGeminiDubConfig
import com.ahcrazy.video2.data.dubbing.testGeminiSpeech
import com.ahcrazy.video2.ui.browser.SmartServerDisclosure
import com.ahcrazy.video2.ui.components.GlassCard
import com.ahcrazy.video2.ui.components.PickerRow
import com.ahcrazy.video2.ui.components.SectionTitle
import com.ahcrazy.video2.ui.components.qualityOptions
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.Video2Appearance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun SettingsScreen(ar: Boolean, onLangChange: (String) -> Unit, onLockNow: () -> Unit,
                   apiKeyRequest: String? = null, onApiKeyRequestHandled: () -> Unit = {}) {
    val ctx = LocalContext.current
    val app = (ctx as android.app.Activity).app()
    val scope = rememberCoroutineScope()
    var newPassword by remember { mutableStateOf("") }
    var pwMsg by remember { mutableStateOf<String?>(null) }
    var hasPw by remember { mutableStateOf(app.settings.appPasswordFlag() ?: app.settings.hasAppPassword()) }
    val maxHeight by app.settings.downloadMaxHeight.collectAsStateWithLifecycle(0)
    val appearance by app.settings.appearance.collectAsStateWithLifecycle("galaxy")
    val smartServers by app.settings.smartServersAllowed.collectAsStateWithLifecycle(false)
    var confirmSmart by remember { mutableStateOf(false) }
    var smartSettingError by remember { mutableStateOf(false) }
    fun setSmartServers(on: Boolean) {
        scope.launch {
            smartSettingError = false
            try { app.settings.setSmartServersAllowed(on) } catch (_: IOException) { smartSettingError = true }
        }
    }
    if (confirmSmart) AlertDialog(onDismissRequest = { confirmSmart = false },
        title = { Text(if (ar) "الخوادم العامة للتحميل الذكي" else "Public servers for smart download") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { SmartServerDisclosure(ar) } },
        confirmButton = { TextButton(onClick = { confirmSmart = false; setSmartServers(true) }) { Text(if (ar) "فعّل" else "Enable") } },
        dismissButton = { TextButton(onClick = { confirmSmart = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
    val backgroundPlayback by app.settings.backgroundPlayback.collectAsStateWithLifecycle(true)
    val cinematic by app.settings.cinematicEffects.collectAsStateWithLifecycle(true)
    val dubScript by app.settings.dubScript.collectAsStateWithLifecycle(true)
    val geminiLiveVoice by app.settings.geminiLiveVoice.collectAsStateWithLifecycle(true)
    val dubDirector by app.settings.dubDirector.collectAsStateWithLifecycle(true)
    val dubMeaning by app.settings.dubMeaningCheck.collectAsStateWithLifecycle(true)
    val secondOpinion by app.settings.transcribeConsensus.collectAsStateWithLifecycle(true)
    val usageReport by app.settings.dailyUsageReport.collectAsStateWithLifecycle(true)
    val autoPip by app.settings.autoPip.collectAsStateWithLifecycle(true)
    val adOn by app.settings.adBlockEnabled.collectAsStateWithLifecycle(true)
    val adMode by app.settings.adBlockMode.collectAsStateWithLifecycle("balanced")
    val filterAds by app.settings.adBlockFilterVideoAds.collectAsStateWithLifecycle(true)
    val concurrency by app.settings.sttConcurrency.collectAsStateWithLifecycle(3)
    val azureRegion by app.settings.azureRegion.collectAsStateWithLifecycle("eastus")
    var region by remember(azureRegion) { mutableStateOf(azureRegion) }
    var sttPref by remember { mutableStateOf("auto") }
    var refPref by remember { mutableStateOf("auto") }
    var trPref by remember { mutableStateOf("auto") }
    var storageMsg by remember { mutableStateOf<String?>(null) }
    val updater = remember { com.ahcrazy.video2.data.AppUpdater(ctx) }
    var upBusy by remember { mutableStateOf(false) }
    var upMsg by remember { mutableStateOf<String?>(null) }
    var upInfo by remember { mutableStateOf<com.ahcrazy.video2.data.UpdateInfo?>(null) }
    var upProgress by remember { mutableStateOf<Float?>(null) }
    val settingsScroll = rememberScrollState()
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    var keysOpen by rememberSaveable { mutableStateOf(false) }
    var initialKey by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(apiKeyRequest) {
        if (apiKeyRequest != null) {
            initialKey = apiKeyRequest
            keysOpen = true
            onApiKeyRequestHandled()
        }
    }
    var usageOpen by rememberSaveable { mutableStateOf(false) }
    if (usageOpen) {
        UsageScreen(ar, com.ahcrazy.video2.core.net.UsageLedgers.shared, probe = {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val keys = com.ahcrazy.video2.data.AppSettings.geminiSlots.mapNotNull { slot -> app.settings.getKey(slot)?.let { slot to it } }
                val models = (com.ahcrazy.video2.data.GeminiTranscriber.MODELS +
                    com.ahcrazy.video2.data.dubbing.GeminiDubModel.entries.map { it.id }).distinct()
                com.ahcrazy.video2.data.GeminiProbe.report(keys, models) +
                    com.ahcrazy.video2.data.ExtraModels.probe(app, keys.map { it.second })
            }
        }) { usageOpen = false }
        return
    }
    if (keysOpen) {
        val checks = remember(app) {
            val timings = java.util.concurrent.ConcurrentHashMap<String, Long>()
            GeminiKeyChecks(models = { timings.clear(); GeminiDubApi(loadGeminiDubConfig(app.settings)).unavailableModels { m, ms -> timings[m.id] = ms } },
                speech = { testGeminiSpeech(app.cacheDir, GeminiDubApi(loadGeminiDubConfig(app.settings))) },
                timings = { timings.entries.sortedBy { it.value }.joinToString("\n") { "\u2066${it.key}\u2069: ${it.value} ms" } })
        }
        ApiKeysScreen(ar, app.settings::hasKey, app.settings::setKey, app.settings::deleteKey,
            initialProvider = initialKey, geminiChecks = checks,
            keyTests = KeyTests(app.settings::getKey, readKeys = app.settings::getKeys),
            keyHints = app.settings::keyHints, removeKeyAt = app.settings::removeKeyAt) { keysOpen = false; initialKey = null }
        return
    }

    val geminiKeyCount = remember(keysOpen) { com.ahcrazy.video2.data.AppSettings.geminiSlots.sumOf { slot: String -> app.settings.keyCount(slot) } }
    val otherKeyCount = remember(keysOpen) {
        com.ahcrazy.video2.data.AppSettings.apiKeyRows.map { it.first }.filter { !it.startsWith("gemini") }.count { app.settings.hasKey(it) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(settingsScroll).padding(horizontal = 14.dp)) {
        Text(if (ar) "الإعدادات" else "Settings", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))

        androidx.compose.material3.OutlinedTextField(query, { query = it }, singleLine = true,
            placeholder = { Text(if (ar) "ابحث في الإعدادات…" else "Search settings…", fontSize = 13.sp) },
            leadingIcon = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) androidx.compose.material3.IconButton(onClick = { query = ""; focus.clearFocus() }) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Close, if (ar) "مسح" else "Clear") } },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp))

        if (query.isBlank()) StatusStrip(ar, geminiKeys = geminiKeyCount, providerKeys = otherKeyCount,
            theme = Video2Appearance.fromStored(appearance).let { if (ar) it.ar else it.en },
            onKeys = { focus.clearFocus(); keysOpen = true }, onUsage = { focus.clearFocus(); usageOpen = true })
        if (query.isNotBlank() && SETTINGS_GROUP_TEXT.none { it.contains(query.trim().lowercase()) })
            Text(if (ar) "مفيش نتائج لـ «${query.trim()}»" else "No results for \"${query.trim()}\"", color = V2.TextDim,
                fontSize = 13.sp, modifier = Modifier.padding(top = 24.dp).fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)

        SettingsGroup("keys", "🔑", if (ar) "مفاتيح ومزوّدين" else "Keys & providers", "مفاتيح api gemini groq azure deepgram مزود keys provider", query, startOpen = true) {
            ApiKeysEntry(ar) { focus.clearFocus(); keysOpen = true }

            SectionTitle("☁️ " + if (ar) "إعداد مزودي الكلام (Azure / Deepgram)" else "Speech providers setup")
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    OutlinedTextField(region, { region = it }, label = { Text(if (ar) "منطقة Speech (مثال: eastus)" else "Speech region (e.g. eastus)", fontSize = 12.sp) },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = { scope.launch { app.settings.setAzureRegion(region) } }) { Text(if (ar) "حفظ المنطقة" else "Save region") }
                    listOf(
                        "إنشاء مورد Speech ومفتاح Azure" to "https://portal.azure.com/#create/Microsoft.CognitiveServicesSpeechServices",
                        "إنشاء حساب ومفتاح Deepgram" to "https://console.deepgram.com/signup",
                        "أسعار وحدود Azure Speech الرسمية" to "https://azure.microsoft.com/en-us/pricing/details/speech/"
                    ).forEach { (label, u) ->
                        TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }) { Text("↗ $label", fontSize = 12.sp) }
                    }
                    Text(if (ar) "طبقة Azure F0 الموثقة: 5 ساعات تفريغ + 500 ألف حرف نطق شهريًا." else "Azure F0 (documented): 5h STT + 500K TTS chars/month.", fontSize = 11.sp, color = V2.TextDim)
                }
            }
        }

        SettingsGroup("live", "📡", if (ar) "ترجمة حية ومتابعة المسلسلات" else "Live captions & followed shows", "ترجمة حية متابعة حلقة جديدة live captions follow episode", query) {
            LiveTools(ar, hasGroqKey = app.settings.hasKey("groq"))
        }

        SettingsGroup("offline", "📴", if (ar) "أصوات الدبلجة بدون إنترنت" else "Offline dubbing voices", "أصوات أوفلاين بدون إنترنت تحميل offline voices supertonic", query) {
            OfflineVoices(ar)
            SpeakerModelCard(ar)
        }

        SettingsGroup("usage", "📊", if (ar) "الموديلات والاستهلاك" else "Models & usage", "استهلاك موديل كوتا usage quota model", query, startOpen = true) {
            UsageEntry(ar) { focus.clearFocus(); usageOpen = true }
        }

        SettingsGroup("dub", "🎙️", if (ar) "الدبلجة والترجمة" else "Dubbing & translation", "دبلجة ترجمة تفريغ مراجعة صوت translation transcription dubbing stt ملخص تاجات", query) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    PickerRow(if (ar) "مزود التفريغ الصوتي" else "Transcription", STTProvider.of(sttPref), STTProvider.entries.filter { it.supportedOnAndroid }, { if (ar) it.titleAr else it.titleEn }) { sttPref = it.id }
                    PickerRow(if (ar) "مراجعة وتدقيق النصوص" else "Proofreading", RefinerProvider.of(refPref), RefinerProvider.entries, { if (ar) it.titleAr else it.titleEn }) { refPref = it.id }
                    PickerRow(if (ar) "مزود الترجمة النصية" else "Translation", TranslatorProvider.of(trPref), TranslatorProvider.entries.filter { it.supportedOnAndroid }, { if (ar) it.titleAr else it.titleEn }) { trPref = it.id }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (ar) "توازي التفريغ: $concurrency" else "Transcription concurrency: $concurrency", modifier = Modifier.weight(1f), fontSize = 13.sp)
                        TextButton(onClick = { scope.launch { app.settings.setSttConcurrency((concurrency - 1).coerceAtLeast(1)) } }) { Text("−") }
                        TextButton(onClick = { scope.launch { app.settings.setSttConcurrency((concurrency + 1).coerceAtMost(4)) } }) { Text("+") }
                    }
                    Text(if (ar) "عدد أجزاء الصوت اللي تتفرغ مع بعض — قلله لو ظهرت أخطاء 429." else "Parallel audio chunks — lower it if you see HTTP 429.", fontSize = 11.sp, color = V2.TextDim)
                }
            }

            SectionTitle("🗂️ " + if (ar) "المكتبة الذكية" else "Smart library")
            GlassCard(Modifier.fillMaxWidth()) {
                val autoNotes by app.videoNotes.auto.collectAsStateWithLifecycle()
                Column {
                    ToggleRow(if (ar) "ملخص وتاجات تلقائية بعد الترجمة" else "Automatic summary and tags after translation", autoNotes) {
                        app.videoNotes.setAuto(it)
                    }
                    Text(if (ar) "بعد ما الترجمة تخلص، التطبيق بيبعت عينة من نص الترجمة لمزود الذكاء الاصطناعي اللي حافظ مفتاحه ويكتب ٣ سطور وتاجات. مرة واحدة لكل فيديو."
                        else "When subtitles finish, a sample of the subtitle text is sent once per video to the AI provider whose key you saved, to write three lines and tags.",
                        fontSize = 11.sp, color = V2.TextDim)
                }
            }
        }

        SettingsGroup("look", "🎨", if (ar) "المظهر واللغة" else "Appearance & language", "مظهر ثيم لغة عربي english theme language", query) {
            AppearancePicker(ar, Video2Appearance.fromStored(appearance)) { theme -> scope.launch { app.settings.setAppearance(theme.id) } }

            SectionTitle("🌐 " + if (ar) "لغة التطبيق" else "App language")
            GlassCard(Modifier.fillMaxWidth()) {
                Row {
                    listOf("ar" to "العربية", "en" to "English").forEach { (code, label) ->
                        val active = (if (ar) "ar" else "en") == code
                        Button(onClick = { onLangChange(code) }, enabled = !active, modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) { Text(label) }
                    }
                }
            }
        }

        SettingsGroup("play", "⬇️", if (ar) "التحميل والتشغيل" else "Downloads & playback", "تحميل جودة تشغيل خلفية pip إعلانات adblock download playback", query) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    PickerRow(if (ar) "أقصى جودة افتراضية" else "Default max quality", maxHeight,
                        qualityOptions(ar).map { it.first }, { h -> qualityOptions(ar).first { it.first == h }.second }) {
                        scope.launch { app.settings.setDownloadMaxHeight(it) }
                    }
                    Text(if (ar) "بتتطبق على التحميل الذكي وجودات HLS." else "Applies to smart downloads and HLS quality.", fontSize = 11.sp, color = V2.TextDim)
                    ToggleRow(if (ar) "السماح بخوادم التحميل الذكي" else "Allow smart download servers", smartServers) {
                        if (it) confirmSmart = true else setSmartServers(false)
                    }
                    Text(if (ar) "الخادم بيستقبل معرّف YouTube فقط لما تطلب التحميل. التحميل المباشر شغّال حتى لو الخوادم مقفولة."
                        else "The server receives the YouTube ID only after you request a download. Direct downloads work with servers off.",
                        fontSize = 11.sp, color = V2.TextDim)
                    if (smartSettingError) Text(if (ar) "ما قدرناش نحفظ الإعداد. حاول تاني." else "Couldn't save the setting. Try again.", color = V2.Gold)
                    ToggleRow(if (ar) "التشغيل في الخلفية" else "Background playback", backgroundPlayback) { scope.launch { app.settings.setBackgroundPlayback(it) } }
                    Text(if (ar) "الصوت يكمل لما تخرج من التطبيق أو تقفل الشاشة، مع إشعار فيه أزرار التحكم (وعلى شاشة القفل)."
                        else "Sound keeps playing when you leave the app or lock the screen, with a notification and lock-screen controls.",
                        fontSize = 11.sp, color = V2.TextDim)
                    ToggleRow(if (ar) "مؤثرات الدبلجة السينمائية" else "Cinematic dubbing effects", cinematic) { scope.launch { app.settings.setCinematicEffects(it) } }
                    ToggleRow(if (ar) "سيناريو دبلجة بلغة منطوقة (طلبات نصية)" else "Spoken dubbing script (text requests)", dubScript) { scope.launch { app.settings.setDubScript(it) } }
                    ToggleRow(if (ar) "مخرج الدبلجة: تعليمات أداء لكل مشهد (طلبات نصية)" else "Dubbing director: acting notes per scene (text requests)", dubDirector) { scope.launch { app.settings.setDubDirector(it) } }
                    ToggleRow(if (ar) "فحص المعنى وإصلاح الأسطر" else "Meaning check and line repair", dubMeaning) { scope.launch { app.settings.setDubMeaningCheck(it) } }
                    ToggleRow(if (ar) "التفريغ بأذنين: محرك تاني يسمع الجزء وموديل يحسم الأسطر المختلفة" else "Two-engine transcription: a second engine listens and a model settles differing lines", secondOpinion) { scope.launch { app.settings.setTranscribeConsensus(it) } }
                    Text(if (ar) "بعد ما Gemini يفرّغ كل جزء، محرك تاني عنده مفتاح (Cohere أو Groq أو Deepgram أو AssemblyAI) يسمع نفس الجزء، والأسطر اللي سمعوها مختلفة بس بيتسأل عنها موديل نصي يختار الصح أو يجمع من كلامهم من غير ما يضيف كلمة. التوقيت وأسماء المتكلمين بتفضل من Gemini. بيصرف طلبات من المحرك التاني (Cohere التجريبي ألف طلب في الشهر)."
                        else "After Gemini transcribes a part, a second engine that has a key (Cohere, Groq, Deepgram or AssemblyAI) listens to the same part, and only the lines they heard differently are shown to a text model, which picks the right one or joins them without adding a word. Times and speaker names stay Gemini's. It spends requests of the second engine (Cohere's trial key: 1,000 a month).",
                        fontSize = 11.sp, color = V2.TextDim)
                    ToggleRow(if (ar) "صوت Gemini Live بعد ما كوتة الأصوات تخلص" else "Gemini Live voice after the speech quota is spent", geminiLiveVoice) { scope.launch { app.settings.setGeminiLiveVoice(it) } }
                    Text(if (ar) "نفس أصوات Gemini من غير حد يومي معلن. كل جملة بتتراجع على النص، ولو الصوت قال حاجة تانية بيتكلم الصوت الاحتياطي اللي بعده. مش هيشتغل غير لما ينجح في «افحص دلوقتي» في شاشة الاستخدام."
                        else "The same Gemini voices with no published daily limit. Every line is checked against its text, and the next backup voice speaks it when the voice said something else. It is used only after it passes “Check now” on the usage screen.",
                        fontSize = 11.sp, color = V2.TextDim)
                    SelfTestCard(ar)
                    ModelCompareCard(ar)
                    KeyDoctorCard(ar)
                    var upgrade by remember { mutableStateOf(com.ahcrazy.video2.data.dubbing.DubUpgrade.enabled(ctx)) }
                    ToggleRow(if (ar) "ترقية الدبلجة بالليل: متحدث كامل لصوت Gemini كل ليلة" else "Night dub upgrade: whole speakers move to Gemini voices", upgrade) {
                        upgrade = it; com.ahcrazy.video2.data.dubbing.DubUpgrade.setEnabled(ctx, it)
                    }
                    Text(if (ar) "لو كوتة Gemini ما كفتش الحلقة كلها، الدبلجة بتخلص في نفس اليوم بأصوات احتياطية. بالليل والموبايل على الشاحن وواي فاي، التطبيق بينقل متحدث كامل (الأهم الأول) لصوت Gemini بقدر الكوتة، ويعيد تركيب الدبلجة. الأسطر اللي Gemini عملها قبل كده ما بتتكلفش تاني."
                        else "When Gemini's quota cannot cover a whole episode, the dub still finishes the same day with backup voices. Overnight, while charging on Wi-Fi, whole speakers (most important first) move to Gemini voices as far as the quota goes and the dub is rendered again. Lines Gemini already made cost nothing.",
                        fontSize = 11.sp, color = V2.TextDim)
                    var autopilot by remember { mutableStateOf(com.ahcrazy.video2.data.dubbing.Autopilot.enabled(ctx)) }
                    ToggleRow(if (ar) "طيار آلي للمسلسلات: ترجمة ودبلجة الحلقة الجديدة بالليل" else "Series autopilot: translate and dub new episodes overnight", autopilot) {
                        autopilot = it; com.ahcrazy.video2.data.dubbing.Autopilot.setEnabled(ctx, it)
                    }
                    Text(if (ar) "لما تحط حلقة جديدة من مسلسل دبلجته قبل كده في المكتبة، التطبيق يترجمها ويدبلجها لوحده والموبايل على الشاحن وواي فاي، حتى لو مقفول. بنفس إعدادات آخر دبلجة Gemini عملتها. مش بيحمّل الحلقات بنفسه."
                        else "When a new episode of a show you dubbed before is in the library, the app translates and dubs it by itself while charging on Wi-Fi, even when closed, with your last Gemini dub settings. It does not download episodes.",
                        fontSize = 11.sp, color = V2.TextDim)
                    Text(if (ar) "صدى الغرفة وبُعد الميكروفون وضبط بداية الجملة على حركة الفم وشدة الصوت (همس/صريخ). لو قفلتها الدبلجة تطلع زي ما هي من غير المؤثرات دي، وموسيقى الفيديو الأصلية والمؤثرات والنبرات ما بتتغيرش في الحالتين. بتتطبق في الدبلجات الجديدة."
                        else "Room echo, microphone distance, lip-sync start nudge and loudness (whisper/shout). Off renders the dub without these; the original music, sound effects and line tones are never changed either way. Applies to new dubs.",
                        fontSize = 11.sp, color = V2.TextDim)
                    ToggleRow(if (ar) "تقرير يومي لاستهلاك المفاتيح" else "Daily key usage report", usageReport) {
                        scope.launch {
                            app.settings.setDailyUsageReport(it)
                            if (it) com.ahcrazy.video2.data.UsageReportScheduler.schedule(app) else com.ahcrazy.video2.data.UsageReportScheduler.cancel(app)
                        }
                    }
                    Text(if (ar) "إشعار هادي كل يوم الساعة 8 بالليل: كل مفتاح Gemini صرف كام طلب، وكام مفتاح لسه فيه كوتا."
                        else "A quiet notification at 8 PM: requests spent per Gemini key and how many keys still have quota.",
                        fontSize = 11.sp, color = V2.TextDim)
                    ToggleRow(if (ar) "صورة داخل صورة تلقائيًا" else "Automatic picture-in-picture", autoPip) { scope.launch { app.settings.setAutoPip(it) } }
                    Text(if (ar) "لما تخرج من التطبيق والفيديو شغّال، الفيديو يصغر في نافذة عايمة ويكمل."
                        else "When you leave the app while a video plays, it shrinks into a floating window and keeps playing.",
                        fontSize = 11.sp, color = V2.TextDim)
                }
            }

            SectionTitle("🛡️ " + if (ar) "مانع الإعلانات" else "AdBlock")
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    ToggleRow(if (ar) "تفعيل مانع الإعلانات" else "Enable AdBlock", adOn) { scope.launch { app.settings.setAdBlockEnabled(it) } }
                    PickerRow(if (ar) "الوضع" else "Mode", adMode, listOf("balanced", "strict"),
                        { if (it == "balanced") (if (ar) "متوازن" else "Balanced") else (if (ar) "صارم" else "Strict") }) {
                        scope.launch { app.settings.setAdBlockMode(it) }
                    }
                    ToggleRow(if (ar) "تصفية إعلانات الفيديو من الكشف" else "Filter video ads from detection", filterAds) {
                        scope.launch { app.settings.setAdBlockFilterVideoAds(it) }
                    }
                    Text(if (ar) "المتوازن بيحجب نطاقات إعلان معروفة وتحويلاتها. الصارم بيضيف نطاقات وقواعد أكتر وبيقفل النوافذ الجديدة. لو موقع اتعطّل، تقدر توقف الحجب من الدرع في التبويب ده بس." else
                        "Balanced blocks known ad hosts and navigations to them. Strict adds more rules and stops new windows. If a site breaks, pause blocking from the shield in that tab.",
                        fontSize = 11.sp, color = V2.TextDim)
                    Text(if (ar) "الحجب جوه المتصفح بس. الإعلانات المدمجة في نفس بث الفيديو ممكن تفضل ظاهرة." else
                        "Blocking is limited to the browser. Ads stitched into the video stream may still appear.", fontSize = 11.sp, color = V2.TextDim)
                }
            }
        }

        SettingsGroup("sec", "🔒", if (ar) "الأمان" else "Security", "كلمة سر قفل حماية password lock", query) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    OutlinedTextField(newPassword, { newPassword = it },
                        placeholder = { Text(if (ar) "كلمة سر جديدة (4 أحرف على الأقل)" else "New password (4+ chars)", fontSize = 12.sp) },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        val ok = app.settings.setAppPassword(newPassword)
                        pwMsg = if (ok) { hasPw = true; newPassword = ""; if (ar) "تم حفظ كلمة السر ✓ (هاش SHA-256 في Keystore)" else "Saved ✓" }
                                else if (ar) "كلمة السر قصيرة جدًا" else "Password too short"
                    }, enabled = newPassword.length >= 4, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text(if (hasPw) (if (ar) "تغيير كلمة السر" else "Change password") else (if (ar) "تفعيل كلمة السر" else "Enable password"))
                    }
                    if (hasPw) Row {
                        TextButton(onClick = onLockNow) { Text(if (ar) "قفل التطبيق الآن" else "Lock now") }
                        TextButton(onClick = { app.settings.removeAppPassword(); hasPw = false }) { Text(if (ar) "إلغاء كلمة السر" else "Remove password", color = V2.Accent) }
                    }
                    pwMsg?.let { Text(it, fontSize = 11.sp, color = V2.TextDim, modifier = Modifier.padding(top = 6.dp)) }
                }
            }
        }

        SettingsGroup("store", "💾", if (ar) "التخزين" else "Storage", "تخزين مساحة تنظيف storage cache", query) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    // Walking every video folder is slow (HLS has thousands of parts): do it off the main thread,
                    // once on open and after each clean-up, instead of on every recomposition.
                    var storageTick by remember { mutableIntStateOf(0) }
                    var usage by remember { mutableStateOf<List<Long>?>(null) }
                    var confirmProgress by remember { mutableStateOf(false) }
                    // Saved dub progress and the translation cache are not "temporary": purging them costs real Gemini requests.
                    val keepInCache = setOf("translation-cache")
                    var cleaning by remember { mutableStateOf(false) }
                    LaunchedEffect(storageTick) {
                        usage = withContext(Dispatchers.IO) {
                            listOf(app.library.videosDir, app.library.thumbsDir, app.library.subtitlesDir, app.library.dubsDir).map(::folderSize) + listOf(
                                File(ctx.filesDir, "kadr-dub-resume"), File(ctx.cacheDir, "translation-cache")).map(::folderSize) +
                                (ctx.cacheDir.listFiles()?.filter { it.name !in keepInCache }?.sumOf { folderSize(it) } ?: 0L)
                        }
                    }
                    val u = usage
                    if (u == null) Text(if (ar) "بنحسب المساحة…" else "Calculating…", fontSize = 12.sp, color = V2.TextDim)
                    else {
                        StorageLine(if (ar) "الفيديوهات" else "Videos", u[0]); StorageLine(if (ar) "المصغرات" else "Thumbnails", u[1])
                        StorageLine(if (ar) "الترجمات" else "Subtitles", u[2]); StorageLine(if (ar) "الدبلجات" else "Dubbing", u[3])
                        StorageLine(if (ar) "الإجمالي (المكتبة)" else "Library total", u.take(4).sum())
                        StorageLine(if (ar) "تقدم الدبلجة المحفوظ" else "Saved dub progress", u[4])
                        StorageLine(if (ar) "كاش الترجمة" else "Translation cache", u[5])
                        StorageLine(if (ar) "ملفات مؤقتة" else "Temporary files", u[6])
                        StorageLine(if (ar) "المساحة الفاضية على الجهاز" else "Free space on device", ctx.filesDir.usableSpace)
                    }
                    fun clean(work: () -> Long) {
                        if (cleaning) return
                        // The cache folder holds the audio a running dub works from, and the saved progress is what a dub resumes from:
                        // wiping either under a working dub made it fail or start over.
                        if (com.ahcrazy.video2.data.dubbing.DubBackground.busy()) {
                            storageMsg = if (ar) "فيه دبلجة أو شغل شغال في الخلفية. استنى يخلص الأول وبعدين نضّف" else "A dub or another job is running in the background. Wait for it to finish, then clean up"
                            return
                        }
                        cleaning = true
                        scope.launch {
                            try {
                                val freed = withContext(Dispatchers.IO) { work() }
                                storageMsg = (if (ar) "اتحرر " else "Freed ") + L10n.fmtBytes(freed)
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { storageMsg = if (ar) "ما قدرناش ننضّف" else "Couldn't clean up" }
                            finally { cleaning = false; storageTick++ }
                        }
                    }
                    Row {
                        OutlinedButton(enabled = !cleaning, onClick = {
                            clean { var freed = 0L; ctx.cacheDir.listFiles()?.filter { it.name !in keepInCache }?.forEach { freed += folderSize(it); it.deleteRecursively() }; freed }
                        }) { Text(if (ar) "تنظيف المؤقت" else "Purge temp", fontSize = 12.sp) }
                        TextButton(enabled = !cleaning, onClick = { confirmProgress = true }) {
                            Text(if (ar) "مسح تقدم الدبلجة" else "Clear dub progress", fontSize = 12.sp, color = V2.Danger)
                        }
                        TextButton(enabled = !cleaning, onClick = {
                            val videos = app.library.videos.value
                            clean {
                                val known = videos.map { File(it.localPath).absolutePath }.toSet() +
                                    videos.mapNotNull { File(it.localPath).parentFile?.absolutePath }
                                var freed = 0L
                                app.library.videosDir.listFiles()?.forEach { f ->
                                    if (f.absolutePath !in known) { freed += folderSize(f); f.deleteRecursively() }
                                }
                                freed
                            }
                        }) { Text(if (ar) "حذف اليتيم" else "Purge orphans", fontSize = 12.sp, color = V2.Accent) }
                    }
                    storageMsg?.let { Text(it, fontSize = 11.sp, color = V2.Mint, modifier = Modifier.padding(top = 6.dp)) }
                    if (confirmProgress) AlertDialog(onDismissRequest = { confirmProgress = false },
                        title = { Text(if (ar) "نمسح تقدم الدبلجة المحفوظ؟" else "Clear saved dub progress?") },
                        text = { Text(if (ar) "الدبلجات اللي مش مكتملة هتبدأ من الأول وهتصرف طلبات Gemini تاني. الدبلجات المحفوظة في المكتبة مش هتتأثر."
                            else "Unfinished dubs will start over and spend Gemini requests again. Dubs saved in the library are not affected.") },
                        confirmButton = { TextButton(onClick = {
                            confirmProgress = false
                            clean { val dir = File(ctx.filesDir, "kadr-dub-resume"); val n = folderSize(dir); dir.deleteRecursively(); n }
                        }) { Text(if (ar) "امسح" else "Clear", color = V2.Danger) } },
                        dismissButton = { TextButton(onClick = { confirmProgress = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
                }
            }
        }

        SettingsGroup("about", "ℹ️", if (ar) "التحديث وعن التطبيق" else "Update & about", "تحديث إصدار عن التطبيق update version about", query) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    Text((if (ar) "الإصدار الحالي: " else "Current version: ") + "${updater.currentVersionName()} · build ${updater.currentVersionCode()}", fontSize = 13.sp)
                    upMsg?.let { Text(it, fontSize = 12.sp, color = V2.Mint, modifier = Modifier.padding(top = 6.dp)) }
                    upProgress?.let { androidx.compose.material3.LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth().padding(top = 8.dp), color = V2.Accent) }
                    Row(Modifier.padding(top = 8.dp)) {
                        OutlinedButton(enabled = !upBusy, onClick = {
                            upBusy = true; upMsg = if (ar) "بدور على تحديث…" else "Checking…"; upInfo = null
                            scope.launch {
                                val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { updater.check() } }
                                upBusy = false
                                r.onSuccess { info ->
                                    upInfo = info
                                    upMsg = if (info == null) (if (ar) "أنت على آخر إصدار ✓" else "You're up to date ✓")
                                            else (if (ar) "فيه تحديث جديد: ${info.versionName}" else "New version: ${info.versionName}")
                                }.onFailure { upMsg = (if (ar) "تعذر الفحص: " else "Check failed: ") + (it.message ?: "") }
                            }
                        }) { Text(if (ar) "افحص التحديثات" else "Check for updates", fontSize = 12.sp) }
                        upInfo?.let { info ->
                            Spacer(Modifier.padding(horizontal = 4.dp))
                            Button(enabled = !upBusy, onClick = {
                                upBusy = true; upProgress = 0f
                                scope.launch {
                                    val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        runCatching { updater.download(info) { p -> upProgress = p } }
                                    }
                                    upBusy = false; upProgress = null
                                    r.onSuccess { f ->
                                        upMsg = if (updater.install(f)) (if (ar) "افتح شاشة التثبيت ووافق" else "Confirm in the installer")
                                                else (if (ar) "اسمح بالتثبيت من التطبيق ده من الشاشة اللي فتحت، وبعدين دوس تحديث تاني" else "Allow installs from this app, then tap Update again")
                                    }.onFailure { upMsg = it.message }
                                }
                            }) { Text(if (ar) "حدّث الآن" else "Update now", fontSize = 12.sp) }
                        }
                    }
                }
            }

            SectionTitle("🩺 " + if (ar) "سجل التشخيص" else "Diagnostics")
            GlassCard(Modifier.fillMaxWidth()) { Column { DevicePanel(ar) } }
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    Text(if (ar) "سجل صغير على جهازك بس (مش بيتبعت لأي حد) بيحفظ سبب الأعطال والتوقفات من غير المفاتيح. لو حاجة فشلت، اضغط «شارك السجل» وابعته."
                        else "A small log that stays on your phone (never uploaded) recording why things crashed or stopped, with keys removed. If something fails, tap Share log and send it.",
                        fontSize = 11.sp, color = V2.TextDim)
                    var diagMsg by remember { mutableStateOf<String?>(null) }
                    Row(Modifier.padding(top = 8.dp)) {
                        OutlinedButton(onClick = {
                            val text = com.ahcrazy.video2.data.DiagLog.recent()
                            if (text.isBlank()) diagMsg = if (ar) "السجل فاضي، مفيش أعطال متسجلة ✓" else "The log is empty ✓"
                            else {
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_SUBJECT, "Kadr diagnostics").putExtra(Intent.EXTRA_TEXT, "$appVersion\n$text")
                                runCatching { ctx.startActivity(Intent.createChooser(send, null)) }
                            }
                        }) { Text(if (ar) "شارك السجل" else "Share log", fontSize = 12.sp) }
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        OutlinedButton(onClick = {
                            com.ahcrazy.video2.data.DiagLog.clear()
                            diagMsg = if (ar) "اتمسح السجل" else "Log cleared"
                        }) { Text(if (ar) "امسح السجل" else "Clear log", fontSize = 12.sp) }
                    }
                    diagMsg?.let { Text(it, fontSize = 12.sp, color = V2.Mint, modifier = Modifier.padding(top = 6.dp)) }
                }
            }

            SectionTitle("📮 " + if (ar) "تقارير الأعطال التلقائية" else "Automatic crash reports")
            GlassCard(Modifier.fillMaxWidth()) {
                val crashOn by app.settings.crashReports.collectAsStateWithLifecycle(false)
                var accountText by remember { mutableStateOf("") }
                var crashMsg by remember { mutableStateOf<String?>(null) }
                var hasAccount by remember { mutableStateOf(app.settings.crashAccount() != null) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (ar) "اختياري ومقفول افتراضيًا. بعد أي توقف مفاجئ، التطبيق يبعت سطر واحد (نوع الخطأ وأول سطور المكان + إصدار التطبيق وموديل الموبايل، من غير مفاتيح ولا أي حاجة عن الفيديوهات) على مشروع Google بتاعك أنت. محتاج ملف حساب خدمة (Service account JSON) من مشروعك مع تفعيل Firestore."
                        else "Optional and off by default. After a crash the app sends one short record (error type, first stack frames, app version, phone model; no keys, nothing about your videos) to your own Google project. Needs a service-account JSON from your project with Firestore enabled.",
                        fontSize = 11.sp, color = V2.TextDim)
                    ToggleRow(if (ar) "إرسال تقارير الأعطال" else "Send crash reports", crashOn) { scope.launch { app.settings.setCrashReports(it) } }
                    OutlinedTextField(accountText, { accountText = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 4,
                        label = { Text(if (hasAccount) (if (ar) "حساب الخدمة محفوظ ✓ (الصق جديد للتغيير)" else "Service account saved ✓ (paste new to replace)")
                            else (if (ar) "الصق محتوى ملف Service account JSON" else "Paste the service-account JSON")) })
                    Row {
                        OutlinedButton(onClick = {
                            val ok = com.ahcrazy.video2.core.util.ServiceAccountJwt.parse(accountText) != null
                            if (ok) { app.settings.setCrashAccount(accountText); accountText = ""; hasAccount = true
                                crashMsg = if (ar) "اتحفظ في التخزين المشفّر" else "Saved in encrypted storage" }
                            else crashMsg = if (ar) "ده مش ملف Service account صالح" else "That is not a valid service-account file"
                        }, enabled = accountText.isNotBlank()) { Text(if (ar) "احفظ" else "Save", fontSize = 12.sp) }
                        if (hasAccount) {
                            Spacer(Modifier.padding(horizontal = 4.dp))
                            OutlinedButton(onClick = { app.settings.setCrashAccount(null); hasAccount = false
                                crashMsg = if (ar) "اتمسح" else "Removed" }) { Text(if (ar) "امسح الحساب" else "Remove", fontSize = 12.sp) }
                        }
                    }
                    crashMsg?.let { Text(it, fontSize = 12.sp, color = V2.Mint) }
                }
            }

            SectionTitle("ℹ️ " + if (ar) "عن التطبيق" else "About")
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    StorageLine(if (ar) "التطبيق" else "App", -1, if (ar) "كادر" else "Kadr")
                    StorageLine(if (ar) "الإصدار" else "Version", -1, appVersion)
                    StorageLine("Bundle / Package", -1, "com.ahcrazy.video2")
                    StorageLine(if (ar) "الهدف" else "Target", -1, "Android 8+ · Media3 ExoPlayer · Kotlin/Compose")
                    Text(if (ar) "الاستخراج: HTML5 video/source · fetch/XHR · Performance log · HLS m3u8 · MP4/WebM/DASH" else "Extraction: HTML5 · fetch/XHR · Performance · HLS · DASH", fontSize = 11.sp, color = V2.TextDim, modifier = Modifier.padding(top = 8.dp))
                    Text(if (ar) "سياسة DRM: التطبيق لا يكسر FairPlay/Widevine/PlayReady أبدًا — كشف وتحذير ومنع تحميل بس." else "DRM policy: never bypass FairPlay/Widevine/PlayReady — detect, warn, refuse.", fontSize = 11.sp, color = V2.Gold, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        Spacer(Modifier.padding(bottom = 90.dp))
    }
}

/** Lower-cased title+keywords of every group, used only to decide whether the search found anything. */
private val SETTINGS_GROUP_TEXT = listOf("أصوات أوفلاين بدون إنترنت تحميل offline voices supertonic", "ترجمة حية متابعة حلقة جديدة live captions follow episode", 
    "مفاتيح ومزوّدين keys providers مفاتيح api gemini groq azure deepgram مزود keys provider",
    "الموديلات والاستهلاك models usage استهلاك موديل كوتا usage quota model",
    "الدبلجة والترجمة dubbing translation دبلجة ترجمة تفريغ مراجعة صوت translation transcription dubbing stt ملخص تاجات",
    "المظهر واللغة appearance language مظهر ثيم لغة عربي english theme language",
    "التحميل والتشغيل downloads playback تحميل جودة تشغيل خلفية pip إعلانات adblock download playback",
    "الأمان security كلمة سر قفل حماية password lock",
    "التخزين storage تخزين مساحة تنظيف storage cache",
    "التحديث وعن التطبيق update about تحديث إصدار عن التطبيق update version about",
).map { it.lowercase() }

/**
 * One collapsible settings section. Collapsed by default; typing in the search box hides groups that don't match
 * and opens the ones that do. [keywords] holds the Arabic and English words people may search for.
 * Opening and closing animates (height + rotating chevron).
 */
@Composable private fun SettingsGroup(id: String, icon: String, title: String, keywords: String, query: String,
                                      startOpen: Boolean = false, content: @Composable () -> Unit) {
    val q = query.trim().lowercase()
    if (q.isNotEmpty() && !("$title $keywords").lowercase().contains(q)) return
    var open by rememberSaveable(id) { mutableStateOf(startOpen) }
    val shown = open || q.isNotEmpty()
    val turn by androidx.compose.animation.core.animateFloatAsState(if (shown) 180f else 0f, label = "group-chevron")
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    GlassCard(Modifier.fillMaxWidth().padding(top = 10.dp).animateContentSize()) {
        Column {
            Row(Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button) {
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove); open = !open
            }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(11.dp)).background(V2.Accent.copy(alpha = .16f)),
                    contentAlignment = Alignment.Center) { Text(icon, fontSize = 17.sp) }
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.ExpandMore, null, tint = V2.TextDim,
                    modifier = Modifier.graphicsLayer { rotationZ = turn })
            }
            androidx.compose.animation.AnimatedVisibility(shown, enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(),
                exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically()) {
                Column { content() }
            }
        }
    }
}

/** Top-of-screen at-a-glance status: saved keys, active theme, shortcut to usage. Tapping a chip opens that screen. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable private fun StatusStrip(ar: Boolean, geminiKeys: Int, providerKeys: Int, theme: String, onKeys: () -> Unit, onUsage: () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusChip(if (geminiKeys > 0) "🔑 Gemini: $geminiKeys" else (if (ar) "🔑 أضف مفتاح Gemini" else "🔑 Add a Gemini key"),
            if (geminiKeys > 0) V2.Mint else V2.Gold, onKeys)
        StatusChip(if (ar) "☁️ مزودين تانيين: $providerKeys" else "☁️ Other providers: $providerKeys", if (providerKeys > 0) V2.Mint else V2.TextDim, onKeys)
        StatusChip(if (ar) "📊 الاستهلاك" else "📊 Usage", V2.Sky, onUsage)
        StatusChip("🎨 $theme", V2.Accent, {})
    }
}

@Composable private fun StatusChip(text: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Box(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(50)).background(color.copy(alpha = .14f))
        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp)) {
        Text(text, fontSize = 12.sp, color = color, fontWeight = FontWeight.SemiBold)
    }
}

@Composable private fun ToggleRow(label: String, value: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(label, fontSize = 13.sp)
            if (hint != null) Text(hint, fontSize = 11.sp, color = V2.TextDim, modifier = Modifier.padding(top = 2.dp))
        }
        Switch(checked = value, onCheckedChange = {
            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove); onChange(it)
        })
    }
}

@Composable private fun StorageLine(label: String, bytes: Long, override: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, fontSize = 12.sp, color = V2.TextDim, modifier = Modifier.weight(1f))
        Text(override ?: L10n.fmtBytes(bytes), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Version name, build number and source commit, so the installed file can be identified. */
private val appVersion = "${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE} · ${BuildConfig.BUILD_REF}"

private fun folderSize(f: File): Long = if (f.exists()) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
