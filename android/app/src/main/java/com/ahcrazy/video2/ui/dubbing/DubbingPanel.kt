package com.ahcrazy.video2.ui.dubbing

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.dubbing.LocalNeuralCast
import com.ahcrazy.video2.core.dubbing.LocalCastOrigin
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.DubVoice
import com.ahcrazy.video2.core.dubbing.DubVoices
import com.ahcrazy.video2.core.dubbing.GeminiDirection
import com.ahcrazy.video2.core.dubbing.DEFAULT_QUOTA_WAIT_MINUTES
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.quotaModeOf
import com.ahcrazy.video2.core.dubbing.azureDubVoices
import com.ahcrazy.video2.data.dubbing.DubSource
import com.ahcrazy.video2.data.dubbing.GeminiStep
import com.ahcrazy.video2.data.dubbing.GeminiTask
import com.ahcrazy.video2.ui.theme.V2
import com.ahcrazy.video2.ui.theme.GlowProgress
import com.ahcrazy.video2.data.dubbing.SpeakerModel
import com.ahcrazy.video2.data.dubbing.SupertonicDownload
import com.ahcrazy.video2.data.dubbing.SupertonicModel
import com.ahcrazy.video2.data.dubbing.SupertonicText
import com.ahcrazy.video2.data.dubbing.EgyptianTtsModel
import com.ahcrazy.video2.data.dubbing.EgyptianTtsModels
import com.ahcrazy.video2.data.dubbing.EgyptianVoiceBank
import com.ahcrazy.video2.data.dubbing.egyptianRuntimePresent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.util.Locale

internal enum class DubPreview { IDLE, PREPARING, PLAYING }
internal data class DubProgress(val done: Int, val total: Int)
internal data class DubNotice(val text: String, val failed: Boolean = false)
internal data class DubbingPanelState(
    val source: DubSource?, val catalog: DubVoices?, val loading: Boolean = false, val loadErrors: List<String> = emptyList(),
    val preview: DubPreview = DubPreview.IDLE, val progress: DubProgress? = null, val notice: DubNotice? = null,
    val azureConfigured: Boolean = false, val androidError: String? = null, val gemini: GeminiPanelState = GeminiPanelState(),
    val activeProvider: DubProvider? = null,
    val localCast: LocalNeuralCast? = null, val localAnalysis: DubProgress? = null,
    val localMediaReady: Boolean = false, val localHasAudioNotes: Boolean = false,
)

private enum class Picker { PROVIDER, LANGUAGE, DIALECT, VOICE, CAST_VOICE }
private data class Choice(val id: String, val label: String, val detail: String? = null)
private const val AUTO_VOICE = ""

/** Extra languages to dub in the same run (Gemini scene casting only) and the finished per-language dubs that can be switched to. */
internal data class MultiLangState(
    val choices: List<Pair<String, String>> = emptyList(), val selected: Set<String> = emptySet(),
    val onToggle: (String) -> Unit = {}, val saved: List<Pair<String, String>> = emptyList(), val onUse: (String) -> Unit = {},
)

/** Presentation only: preview and save get the same concrete voice, not a request to re-run Auto. */
@Composable
internal fun DubbingPanel(
    title: String, ar: Boolean, state: DubbingPanelState,
    onPreview: (DubVoice) -> Unit, onStopPreview: () -> Unit, onSave: (DubVoice) -> Unit, onCancelSave: () -> Unit,
    onChoiceChanged: () -> Unit, onRefresh: () -> Unit, onSettings: () -> Unit, onInstall: () -> Unit,
    onAzureSettings: (() -> Unit)? = null, onGeminiSettings: (() -> Unit)? = null,
    onGeminiPreview: (GeminiOptions) -> Unit = {}, onGeminiSave: (GeminiOptions) -> Unit = {},
    onGeminiDirection: (GeminiDirection) -> Unit = {}, onGeminiFallbackChange: () -> Unit = {},
    initialProvider: DubProvider = DubProvider.ANDROID,
    onGeminiResume: (GeminiOptions) -> Unit = {}, onGeminiRetrySkipped: (GeminiOptions) -> Unit = {}, onGeminiRetryNow: (GeminiOptions) -> Unit = {},
    multi: MultiLangState = MultiLangState(),
    autoStart: Boolean = false,
    onLocalAnalyze: (Boolean) -> Unit = {}, onLocalVoiceChange: (Int, String) -> Unit = { _, _ -> },
    onLocalPreview: (DubVoice, Int?) -> Unit = { _, _ -> }, onLocalSave: (DubVoice) -> Unit = {},
    onNeuralSave: ((DubVoice, Boolean, Boolean) -> Unit)? = null,
    onEgyptianPreview: ((EgyptianTtsModel, DubVoice, Boolean, Int?) -> Unit)? = null,
    onEgyptianSave: ((EgyptianTtsModel, DubVoice, Boolean, Boolean) -> Unit)? = null,
) {
    var selectedProvider by remember { mutableStateOf(initialProvider) }
    val provider = state.activeProvider?.takeIf { state.progress != null } ?: selectedProvider
    LaunchedEffect(state.activeProvider) { state.activeProvider?.let { selectedProvider = it } }
    val neuralLocal = provider == DubProvider.SUPERTONIC
    val context = androidx.compose.ui.platform.LocalContext.current
    val localPrefs = remember(context) { context.getSharedPreferences("offline-voices", android.content.Context.MODE_PRIVATE) }
    var multiLocal by remember { mutableStateOf(localPrefs.getBoolean("multi-cast", true)) }
    // Off each time the sheet opens: consent to sending text is separate from choosing on-device speech.
    var onlineWording by remember { mutableStateOf(false) }
    val multiple = neuralLocal && multiLocal
    val speakerDownload by SpeakerModel.state.collectAsState()
    val speakerReady = remember(speakerDownload, state.loading) { SpeakerModel.isReady(context) }
    var editSpeaker by remember { mutableStateOf<Int?>(null) }
    var confirmReanalysis by remember { mutableStateOf(false) }
    var egyptianModel by remember { mutableStateOf<EgyptianTtsModel?>(null) }
    var egyptianRevision by remember { mutableStateOf(0) }
    val egyptianRuntime = remember(context) { egyptianRuntimePresent(context) }
    val egyptianStore = remember(context) { EgyptianTtsModels(context) }
    val egyptianReady = remember(egyptianModel, egyptianRevision) {
        egyptianRuntime && egyptianModel?.let(egyptianStore::ready) == true
    }
    val refSlots by produceState(emptyList<String>(), egyptianModel, egyptianRevision) {
        value = if (egyptianModel == null) emptyList() else withContext(Dispatchers.IO) {
            EgyptianVoiceBank(context.noBackupFilesDir).slots()
        }
    }
    val download by SupertonicDownload.state.collectAsState()
    val modelReady = remember(download, state.loading) { SupertonicModel.isReady(context) }
    val neuralCatalog = remember(modelReady, egyptianModel, egyptianReady, refSlots) {
        val egyptian = egyptianModel
        if (egyptian == null) SupertonicText.catalog(modelReady)
        else DubVoices(refSlots.map { id ->
            DubVoice(id, "ar-EG", false, !egyptianReady, 500, 100, DubProvider.SUPERTONIC,
                "Reference $id", "صوت مرجعي $id")
        }, refSlots.firstOrNull(), engineLabel = egyptian.label)
    }
    val azure = provider == DubProvider.AZURE
    val gemini = provider == DubProvider.GEMINI
    val catalog = when (provider) {
        DubProvider.ANDROID -> state.catalog
        DubProvider.AZURE -> azureDubVoices
        DubProvider.GEMINI -> null
        DubProvider.SUPERTONIC -> neuralCatalog
    }
    val source = state.source
    val preferred = remember(source?.language) {
        Locale.forLanguageTag(source?.language.orEmpty().replace('_', '-')).takeUnless { it.language == "auto" } ?: Locale.ROOT
    }
    var languageOverride by remember { mutableStateOf<String?>(null) }
    var dialectOverride by remember { mutableStateOf<String?>(null) }
    var voiceOverride by remember { mutableStateOf<String?>(null) }
    var allowNetwork by remember { mutableStateOf(false) }
    val speedPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("gemini-speed", android.content.Context.MODE_PRIVATE)
    var geminiOptions by remember(source, provider) { mutableStateOf(GeminiOptions(false, false,
        egyptianArabic = preferred.language == "ar" && preferred.country in setOf("", "EG"),
        parallelLanes = speedPrefs.getInt("lanes40", 40).coerceIn(1, 40), speechFlash = speedPrefs.getBoolean("flash", true),
        speechLite = speedPrefs.getBoolean("lite", true), speech31 = com.ahcrazy.video2.data.ExtraModels.isVerified(com.ahcrazy.video2.data.dubbing.GeminiDubModel.SPEAK_31.id), speech25 = com.ahcrazy.video2.data.ExtraModels.isVerified(com.ahcrazy.video2.data.dubbing.GeminiDubModel.SPEAK_25.id),
        mixModels = speedPrefs.getBoolean("mix", false),
        quotaMode = quotaModeOf(speedPrefs.getString("quotaMode", null)),
        quotaWaitMinutes = speedPrefs.getInt("quotaWait", DEFAULT_QUOTA_WAIT_MINUTES))) }
    var picker by remember { mutableStateOf<Picker?>(null) }
    val language = languageOverride ?: preferred.language
    val defaultDialect = remember(catalog, language, preferred) {
        if (language.isBlank()) "" else catalog?.initialDialect(if (language == preferred.language) preferred.toLanguageTag() else language).orEmpty()
    }
    val dialect = dialectOverride ?: defaultDialect
    val dialects = remember(catalog, language) { catalog?.dialects(language).orEmpty() }
    val voices = remember(catalog, dialect) { catalog?.forDialect(dialect).orEmpty() }
    val selected = voices.firstOrNull { it.id == voiceOverride }
    val resolved = remember(catalog, dialect, voiceOverride, allowNetwork, multiple) { catalog?.resolve(dialect, if (multiple) null else voiceOverride, allowNetwork) }
    val working = state.progress != null
    val geminiBusy = working || state.preview != DubPreview.IDLE
    val ready = !state.loading && !working && state.localAnalysis == null
    val localIdle = ready && state.preview == DubPreview.IDLE
    val refsCover = egyptianModel == null || !multiple || state.localCast?.speakers?.all { it.voiceId in refSlots } == true
    val enabled = ready && source != null && if (gemini) {
        !geminiBusy && state.gemini.configured && state.gemini.inputError == null && geminiOptions.consented
    } else resolved != null && (!azure || state.azureConfigured) && (!multiple || state.localCast != null && localIdle) &&
        (!neuralLocal || refsCover && (egyptianModel == null || egyptianReady))
    // Opened from the "quota is back" reminder: the earlier run already had the user's consent, so carry on by itself, once.
    var autoStarted by remember { mutableStateOf(false) }
    val readyToAuto = autoStart && gemini && ready && source != null && !geminiBusy && state.gemini.configured && state.gemini.inputError == null
    LaunchedEffect(readyToAuto) {
        if (readyToAuto && !autoStarted) {
            autoStarted = true
            geminiOptions = geminiOptions.copy(allowAudio = true, allowText = true)
            onGeminiSave(geminiOptions)
        }
    }
    val providerTitle = if (ar) "نوع الصوت" else "Voice provider"
    val auto = if (ar) "اختيار تلقائي" else "Auto"
    val placeholder = if (ar) "اختار من المتاح" else "Choose from the engine"
    val languageTitle = if (ar) "لغة النص" else "Text language"
    val dialectTitle = if (ar) "اللهجة / المنطقة" else "Accent / region"
    val voiceTitle = if (ar) "الصوت" else "Voice"

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, tint = V2.Accent)
            Column(Modifier.weight(1f)) {
                Text(if (ar) "دبلجة الفيديو" else "Dub video", style = MaterialTheme.typography.titleLarge)
                Text(title, style = MaterialTheme.typography.bodySmall, color = V2.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        source?.let {
            val label = if (it.translated) {
                if (ar) "الترجمة المحفوظة" else "Saved translation"
            } else {
                if (ar) "النص الأصلي المحفوظ" else "Saved original text"
            }
            Text(if (ar) "$label · ${it.plan.lines.size} سطر" else "$label · ${it.plan.lines.size} cues",
                style = MaterialTheme.typography.labelMedium, color = V2.Accent)
        }
        Text(if (ar) "اللهجة بتغيّر النطق، مش كلام الترجمة." else "An accent changes pronunciation, not the saved wording.",
            style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
        if (state.loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(if (ar) "بنجهّز نص الدبلجة وإعدادات الأصوات…" else "Loading subtitles and voice settings…",
                style = MaterialTheme.typography.bodySmall)
        }
        DubSelector("provider", providerTitle, providerLabel(provider, ar, egyptianModel?.label), !working && (!gemini || !geminiBusy)) { picker = Picker.PROVIDER }
        if (gemini) {
            GeminiDubbingControls(ar, state.gemini, source?.plan, state.loading, geminiBusy, geminiOptions,
                onOptions = {
                    if (geminiOptions.allowModelFallback != it.allowModelFallback) onGeminiFallbackChange()
                    geminiOptions = it
                    speedPrefs.edit().putInt("lanes40", it.parallelLanes).putBoolean("flash", it.speechFlash)
                        .putBoolean("lite", it.speechLite).putBoolean("s31", it.speech31).putBoolean("s25", it.speech25).putBoolean("mix", it.mixModels)
                        .putString("quotaMode", it.quotaMode.name).putInt("quotaWait", it.quotaWaitMinutes).apply()
                    onChoiceChanged()
                }, onDirection = onGeminiDirection, onSettings = onGeminiSettings,
                onResume = { onGeminiResume(geminiOptions) }, onRetrySkipped = { onGeminiRetrySkipped(geminiOptions) },
                onRetryNow = { onGeminiRetryNow(geminiOptions) }, nameKey = title)
        } else if (azure) {
            Text(if (ar) "أصوات Microsoft Azure Speech مولّدة بنطق أقرب للطبيعي. مش استنساخ لصوت صاحب الفيديو." else
                "Microsoft Azure Speech generates more natural-sounding speech. It doesn't clone the original speaker.",
                style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
            if (!state.loading && !state.azureConfigured) {
                Text(if (ar) "أضف مفتاح Azure Speech من الإعدادات ← مفاتيح الـAPI، واحفظ منطقة مورد Speech في إعدادات مزوّدي الكلام." else
                    "Add an Azure Speech key under Settings → API keys, and set your Speech resource region under Speech providers.",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold)
                onAzureSettings?.let { open ->
                    OutlinedButton(onClick = open, enabled = !working, modifier = Modifier.fillMaxWidth().testTag("dubbing.azure.settings")) {
                        Text(if (ar) "افتح إعدادات Azure" else "Open Azure settings")
                    }
                }
            }
        } else if (neuralLocal) {
            if (onEgyptianPreview != null && onEgyptianSave != null && egyptianRuntime) {
                Text(if (ar) "محرك الدبلجة المحلي" else "On-device dubbing engine", style = MaterialTheme.typography.titleMedium)
                (listOf<EgyptianTtsModel?>(null) + EgyptianTtsModel.entries).forEach { model ->
                    Row(Modifier.fillMaxWidth().selectable(selected = egyptianModel == model, enabled = localIdle, role = Role.RadioButton,
                        onClick = { egyptianModel = model; languageOverride = null; dialectOverride = null; voiceOverride = null; onChoiceChanged() }),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = egyptianModel == model, onClick = null, enabled = localIdle)
                        Text(model?.label?.plus(if (ar) " · تجريبي" else " · experimental") ?: "Supertonic 3")
                    }
                }
            }
            if (egyptianModel == null) Text(if (ar) "١٠ أصوات عصبية على الجهاز. توليد الصوت لا يحتاج إنترنت. العربية فصحى تقريباً؛ اسمع معاينة قبل البداية."
                else "10 on-device neural voices. Speech generation needs no internet. Arabic is mostly standard; preview a voice before starting.",
                style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf(false, true).forEach { mode ->
                    Row(Modifier.fillMaxWidth().selectable(selected = multiLocal == mode, enabled = localIdle, role = Role.RadioButton,
                        onClick = { multiLocal = mode; voiceOverride = null; localPrefs.edit().putBoolean("multi-cast", mode).apply(); onChoiceChanged() })
                        .testTag(if (mode) "dubbing.neural.multi" else "dubbing.neural.single"), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = multiLocal == mode, onClick = null, enabled = localIdle)
                        Text(if (mode) (if (ar) "متعدد المتحدثين تلقائيًا" else "Automatic multi-speaker") else
                            (if (ar) "متحدث واحد — صوت تختاره" else "Single speaker — choose one voice"), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (onNeuralSave != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = onlineWording, onCheckedChange = { onlineWording = it }, enabled = localIdle,
                        modifier = Modifier.testTag("dubbing.neural.wording"))
                    Column(Modifier.weight(1f)) {
                        Text(if (ar) "تحسين واختصار نص الدبلجة قبل الحفظ" else "Improve and shorten dubbing text before saving")
                        Text(if (ar) "اختياري: يرسل نص الترجمة لمزوّد النصوص المتصل (مثل Gemini)، والصوت يظل محليًا. قد يتخطّى سطورًا طويلة جدًا لو لم تناسب وقتها."
                            else "Optional: sends subtitle text to a configured text provider (such as Gemini); speech stays on device. Very long cues may be skipped if they cannot fit.",
                            style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
                    }
                }
            }
            egyptianModel?.let { model ->
                EgyptianVoiceControls(model, ar, localIdle, egyptianReady, refSlots, onChanged = { egyptianRevision++ })
                if (!refsCover && multiple) Text(if (ar) "اختار مرجعًا متاحًا لكل متحدث قبل البدء." else "Assign an available reference to every speaker before starting.", color = V2.Gold, style = MaterialTheme.typography.bodySmall)
            }
            if (egyptianModel == null && !modelReady) {
                if (download.running) {
                    LinearProgressIndicator(progress = { download.done.toFloat() / SupertonicModel.totalBytes }, modifier = Modifier.fillMaxWidth())
                    Text("${download.done / 1_000_000} / ${SupertonicModel.totalBytes / 1_000_000} MB", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = SupertonicDownload::cancel, enabled = !working) { Text(if (ar) "إيقاف التنزيل" else "Stop download") }
                } else {
                    Button(onClick = { SupertonicDownload.start(context) }, enabled = !working, modifier = Modifier.fillMaxWidth().testTag("dubbing.neural.download")) {
                        Text(if (ar) "نزّل الأصوات العصبية (${SupertonicModel.totalBytes / 1_000_000} ميجا)" else "Download neural voices (${SupertonicModel.totalBytes / 1_000_000} MB)")
                    }
                    download.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = V2.Gold) }
                }
            }
        } else state.androidError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = V2.Danger) }
        state.loadErrors.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = V2.Danger) }
        if (catalog != null && !state.loading) {
            DubSelector("language", languageTitle, language.takeIf { it.isNotBlank() }?.let { localeName(it, ar, false) } ?: placeholder,
                ready && catalog.languages.isNotEmpty()) { picker = Picker.LANGUAGE }
            DubSelector("dialect", dialectTitle, dialect.takeIf { it.isNotBlank() }?.let { localeName(it, ar, true) } ?: placeholder,
                ready && dialects.isNotEmpty()) { picker = Picker.DIALECT }
            if (!multiple) DubSelector("voice", voiceTitle, selected?.let { voiceLabel(it, ar) } ?: voiceOverride?.let(::isolate) ?: auto,
                ready && voices.isNotEmpty()) { picker = Picker.VOICE }
            val availability = when {
                catalog.voices.isEmpty() -> if (ar) "المحرّك مش عارض أصوات. راجع إعدادات النطق ونزّل بيانات الصوت." else "The engine reports no voices. Check speech settings and download voice data."
                language.isBlank() -> if (ar) "اختار لغة النص الأول عشان تظهر اللهجات والأصوات." else "Choose the language of the saved text to see its accents and voices."
                dialect !in dialects -> if (ar) "اللغة أو اللهجة دي مش موجودة في قائمة المحرّك." else "The engine doesn't list this language or accent."
                !multiple && voiceOverride != null && selected == null -> if (ar) "الصوت ده مش موجود دلوقتي. اختار صوت تاني أو ارجع للتلقائي." else "That voice is no longer listed. Choose another voice or Auto."
                !multiple && selected?.needsDownload == true -> if (ar) "الصوت ده محتاج تنزيل بياناته الأول." else "This voice needs to be downloaded first."
                resolved == null && voices.any { !it.needsDownload && it.network } -> if (ar) "الصوت المتاح يحتاج إنترنت. اسمح بيه أو اختار صوت على الجهاز." else "The available voice needs internet. Allow it or choose an on-device voice."
                resolved == null -> if (ar) "مفيش صوت جاهز للهجة دي. نزّل صوت أو اختار لهجة متاحة." else "No voice for this accent is ready. Download one or choose an available accent."
                multiple -> if (ar) "الأصوات المحلية جاهزة للتوزيع" else "On-device voices ready for casting"
                else -> "${voiceLabel(resolved, ar)} · ${voiceAvailability(resolved, ar)}"
            }
            Text(availability, style = MaterialTheme.typography.bodySmall, color = if (resolved != null) V2.Mint else V2.Gold,
                modifier = Modifier.testTag("dubbing.availability"))
            if (azure || voices.any { it.network && !it.needsDownload }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allowNetwork, onCheckedChange = { allowNetwork = it; onChoiceChanged() },
                        enabled = ready && (!azure || state.azureConfigured), modifier = Modifier.testTag("dubbing.network"))
                    val consent = if (azure) {
                        if (ar) "أوافق على إرسال نص العيّنة أو السطور اللي هتتدبلج إلى Microsoft Azure لما أضغط معاينة أو ابدأ. مفيش رفع للفيديو أو صوته. الاستخدام بيتحسب على حساب Azure بتاعي."
                        else "Allow sending preview or dub subtitle text to Microsoft Azure when I tap Preview or Start. No video or original audio is uploaded. Usage counts against my Azure account."
                    } else if (ar) "اسمح بأصوات بتحتاج النت. المحرّك ممكن يرسل النص لخدمته."
                    else "Allow online voices. The engine may send the text to its service."
                    Text(consent, style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
                }
            }
        }
        if (multiple) {
            val cast = state.localCast
            Text(if (ar) "تحليل المتحدثين وتوزيع الأصوات" else "Speaker analysis and casting", style = MaterialTheme.typography.titleMedium)
            Text(if (ar) "التعرّف من الصوت تقديري (حتى 8 مجموعات محلياً)؛ السطور القصيرة قد تتبع المتحدث السابق. راجع التوزيع وعدّله."
                else "On-device recognition estimates up to 8 voice groups; short cues may follow their neighbour. Review and adjust the cast.",
                style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
            if (!state.localMediaReady && !state.loading) {
                Text(if (ar) "الوضع المتعدد يحتاج فيديو أو صوت محفوظ على الجهاز." else "Multi-speaker mode needs saved local audio/video.",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold)
            } else if (!speakerReady) {
                if (speakerDownload.running) {
                    LinearProgressIndicator(progress = { speakerDownload.done.toFloat() / SpeakerModel.SIZE }, modifier = Modifier.fillMaxWidth())
                    Text("${speakerDownload.done / 1_000_000} / ${SpeakerModel.SIZE / 1_000_000} MB", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = SpeakerModel::cancel, enabled = !working) { Text(if (ar) "إيقاف التنزيل" else "Stop download") }
                } else {
                    Button(onClick = { SpeakerModel.start(context) }, enabled = localIdle && state.localMediaReady,
                        modifier = Modifier.fillMaxWidth().testTag("dubbing.neural.speaker.download")) {
                        Text(if (ar) "نزّل موديل التعرّف على المتحدثين (26 ميجا)" else "Download speaker recognition (26 MB)")
                    }
                    speakerDownload.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = V2.Gold) }
                }
            }
            state.localAnalysis?.let { p ->
                LinearProgressIndicator(progress = { p.done.toFloat() / p.total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
                Text(if (ar) "تحليل الصوت محليًا: ⁦${p.done} / ${p.total}⁩" else "Analyzing audio on device: ${p.done} / ${p.total}",
                    style = MaterialTheme.typography.bodySmall, color = V2.Accent)
            }
            if (cast == null) {
                OutlinedButton(onClick = { onLocalAnalyze(false) }, enabled = localIdle && source != null && state.localMediaReady && (speakerReady || state.localHasAudioNotes),
                    modifier = Modifier.fillMaxWidth().testTag("dubbing.neural.analyze")) {
                    Text(if (ar) "حلّل المتحدثين محليًا" else "Analyze speakers on device")
                }
            } else {
                val counts = remember(cast) { cast.matches.values.groupingBy { it }.eachCount() }
                Text(if (ar) "${cast.speakers.size} مجموعات صوتية · ${if (cast.origin == LocalCastOrigin.DEVICE) "تحليل محلي محفوظ" else "ملاحظات صوتية محفوظة"}"
                    else "${cast.speakers.size} voice groups · ${if (cast.origin == LocalCastOrigin.DEVICE) "saved on-device analysis" else "saved audio annotations"}",
                    style = MaterialTheme.typography.bodyMedium, color = V2.Mint)
                if (cast.uncertain.isNotEmpty()) Text(if (ar) "${cast.uncertain.size} سطر بتوزيع تقديري." else "${cast.uncertain.size} cues have estimated assignments.",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold)
                cast.speakers.forEach { speaker ->
                    val register = when (speaker.register) {
                        GeminiRegister.MASCULINE -> if (ar) "نبرة رجالية" else "Masculine register"
                        GeminiRegister.FEMININE -> if (ar) "نبرة نسائية" else "Feminine register"
                        GeminiRegister.UNKNOWN -> if (ar) "النبرة غير مؤكدة" else "Uncertain register"
                    }
                    val chosen = voices.firstOrNull { it.id == speaker.voiceId }?.let { voiceLabel(it, ar) } ?: speaker.voiceId
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Column(Modifier.weight(1f)) {
                            DubSelector("cast.voice.${speaker.id}", (if (ar) "متحدث ${speaker.id} · $register" else "Speaker ${speaker.id} · $register"), chosen,
                                localIdle && voices.isNotEmpty()) { editSpeaker = speaker.id; picker = Picker.CAST_VOICE }
                            Text(if (ar) "${counts[speaker.id] ?: 0} سطر" + (if (speaker.overridden) " · اختيار يدوي" else "")
                                else "${counts[speaker.id] ?: 0} cues" + (if (speaker.overridden) " · manual choice" else ""),
                                style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
                        }
                        TextButton(onClick = { resolved?.let { voice ->
                            val egyptian = egyptianModel
                            if (egyptian != null) onEgyptianPreview?.invoke(egyptian, voice, true, speaker.id)
                            else onLocalPreview(voice, speaker.id)
                        } }, enabled = localIdle && resolved != null && (egyptianModel == null || egyptianReady && speaker.voiceId in refSlots),
                            modifier = Modifier.testTag("dubbing.cast.preview.${speaker.id}")) {
                            Text(if (ar) "اسمع" else "Listen")
                        }
                    }
                }
                if (cast.speakers.groupingBy { it.voiceId }.eachCount().values.any { it > 1 }) {
                    Text(if (ar) "بعض المتحدثين يشتركون في صوت؛ المتاح 5 أصوات لكل نبرة. تقدر تختار يدويًا."
                        else "Some speakers share a voice; there are five voices per register. You can override them manually.",
                        style = MaterialTheme.typography.bodySmall, color = V2.Gold)
                }
                TextButton(onClick = { confirmReanalysis = true }, enabled = localIdle && speakerReady && state.localMediaReady) {
                    Text(if (ar) "إعادة التحليل المحلي" else "Re-analyze on device")
                }
            }
        }
        state.notice?.let {
            Text(it.text, style = MaterialTheme.typography.bodySmall, color = if (it.failed) V2.Danger else V2.Mint,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (gemini) {
            state.gemini.alternates.forEach { (task, model) ->
                Text(if (ar) "بديل ${task.label(true)}: \u2066${model.id}\u2069" else "${task.label(false)} alternate: ${model.id}",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            state.gemini.lanes?.let { LaneStatusList(ar, it) }
            state.gemini.waiting?.let { wait ->
                val left = countdownSeconds(wait.untilMs, wait.seconds)
                val key = if (wait.keyCount > 1) (if (ar) " · مفتاح ${wait.keyIndex + 1} من ${wait.keyCount}" else " · key ${wait.keyIndex + 1} of ${wait.keyCount}") else ""
                Text(if (ar) "${wait.task.label(true)} · بنستنى $left ث عشان حدّ الاستخدام وبعدين نكمّل من نفس السطر$key · \u2066${wait.model.id}\u2069"
                    else "${wait.task.label(false)} · waiting ${left}s for the rate limit, then resuming the same cue$key · ${wait.model.id}",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("dubbing.gemini.waiting"))
            }
            state.gemini.keyNote?.let { note ->
                Text(if (ar) "مفتاح ${note.from + 1} وصل للحد. كمّلنا بمفتاح ${note.to + 1} من ${note.keyCount}."
                    else "Key ${note.from + 1} reached its limit. Continuing with key ${note.to + 1} of ${note.keyCount}.",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("dubbing.gemini.keySwitch"))
            }
            if (state.gemini.usingGroq) {
                Text(if (ar) "كل مفاتيح Gemini خلصت حصتها. بنكمّل باقي الملف بـ Groq (مجاني). السطور اللي اتولّدت قبل كده اتحفظت."
                    else "Every Gemini key is out of quota. Finishing the rest with Groq (free). Lines already generated are kept.",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("dubbing.gemini.groq"))
                if (state.gemini.groqWaitSeconds > 0) Text(if (ar) "Groq · بنستنى ${state.gemini.groqWaitSeconds} ث وبعدين نكمّل"
                    else "Groq · waiting ${state.gemini.groqWaitSeconds}s, then resuming", style = MaterialTheme.typography.bodySmall, color = V2.Gold)
            }
            if (state.gemini.analysisRestored) Text(if (ar) "استرجعنا تحليل المتحدثين المحفوظ من قبل، من غير ما نصرف حصة." else "Restored the saved speaker analysis without spending quota.",
                style = MaterialTheme.typography.bodySmall, color = V2.Mint)
            if (state.gemini.resumed > 0) Text(if (ar) "كمّلنا من حيث وقفنا: ${state.gemini.resumed} سطر كان اتولّد قبل كده." else "Resumed: ${state.gemini.resumed} cues were already generated earlier.",
                style = MaterialTheme.typography.bodySmall, color = V2.Mint, modifier = Modifier.testTag("dubbing.gemini.resumed"))
        }
        val geminiStage = state.gemini.stage.takeIf { gemini || neuralLocal }
        geminiStage?.let {
            val stageRoute = state.gemini.route?.takeIf { r -> r.task == it.task }
            val model = stageRoute?.model ?: it.task?.let { task -> state.gemini.alternates[task] ?: task.primary }
            val keyTag = stageRoute?.takeIf { r -> r.keyCount > 1 }?.let { r -> (if (ar) " · مفتاح ${r.keyIndex + 1}/${r.keyCount}" else " · key ${r.keyIndex + 1}/${r.keyCount}") }.orEmpty()
            state.gemini.overloaded?.let { busy ->
                Text(if (ar) "سيرفر Gemini زحمة (503). بنعيد المحاولة وبعدها نجرّب موديل أو مفتاح تاني: \u2066${busy.model.id}\u2069"
                    else "Gemini is overloaded (503). Retrying, then trying another model or key: ${busy.model.id}",
                    style = MaterialTheme.typography.bodySmall, color = V2.Gold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            // A text step has no counter: a running clock shows the dub is alive (these steps can take minutes when a model is slow).
            val textStep = it.step == GeminiStep.WORDING_SCRIPT || it.step == GeminiStep.WORDING_SHORTEN || it.step == GeminiStep.ACTING_NOTES || it.step == GeminiStep.QUALITY_REVIEW
            var seconds by remember(it.step) { mutableStateOf(0) }
            if (textStep) LaunchedEffect(it.step) { while (true) { kotlinx.coroutines.delay(1_000); seconds++ } }
            Text(it.label(ar) + (if (textStep) " · %d:%02d".format(seconds / 60, seconds % 60) else "") + keyTag + (model?.let { model -> " · ${isolate(model.id)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = V2.TextDim,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("dubbing.gemini.stage"))
            if (it.total > 0) LinearProgressIndicator(progress = { (it.part - 1).coerceAtLeast(0).toFloat() / it.total },
                modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.progress?.let { p ->
            if (geminiStage == null) {
                GlowProgress(p.done.toFloat() / p.total.coerceAtLeast(1), modifier = Modifier.fillMaxWidth())
                val generating = if (ar) "جارٍ التوليد: \u2066${p.done} / ${p.total}\u2069" else "Generating: ${p.done} / ${p.total}"
                val model = state.gemini.alternates[GeminiTask.SPEECH] ?: GeminiTask.SPEECH.primary
                val route = state.gemini.route?.takeIf { it.task == GeminiTask.SPEECH }
                val engine = when {
                    state.gemini.usingGroq -> "Groq Orpheus"
                    route != null && route.keyCount > 1 -> (if (ar) "مفتاح ${route.keyIndex + 1}/${route.keyCount} · " else "key ${route.keyIndex + 1}/${route.keyCount} · ") + isolate(route.model.id)
                    else -> isolate((route?.model ?: model).id)
                }
                Text(if (gemini) "$generating · $engine" else "$generating · ${providerLabel(provider, ar, egyptianModel?.label)}", style = MaterialTheme.typography.bodySmall)
                if (!gemini) LocalProgressDetail(p, ar)
            }
            OutlinedButton(onClick = onCancelSave, modifier = Modifier.fillMaxWidth().testTag("dubbing.cancel")) {
                Text(if (ar) "إيقاف التوليد" else "Cancel generation")
            }
        } ?: run {
            if (gemini && state.preview == DubPreview.IDLE && multi.choices.isNotEmpty()) {
                Text(if (ar) "دبلجة بلغات تانية في نفس التشغيلة (بعد اللغة الأساسية)" else "Also dub in other languages (after the main one)",
                    style = MaterialTheme.typography.titleSmall)
                Text(if (ar) "كل لغة بتتترجم وبتتدبلج بنفس تقسيم الأصوات رجل/ست. لو جمناي وقف، السطور دي بتتساب من غير نطق بدل صوت لغة تانية."
                    else "Each language is translated and dubbed with the same male/female casting. If Gemini stops, those lines are left unspoken rather than read in another language's voice.",
                    style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
                multi.choices.chunked(3).forEach { rowItems ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        rowItems.forEach { (code, label) ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Checkbox(checked = code in multi.selected, onCheckedChange = { multi.onToggle(code) })
                                Text(label, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (state.preview == DubPreview.IDLE && multi.saved.isNotEmpty()) {
                Text(if (ar) "دبلجات محفوظة بلغات مختلفة" else "Saved dubs in other languages", style = MaterialTheme.typography.titleSmall)
                multi.saved.forEach { (code, label) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { multi.onUse(code) }) { Text(if (ar) "استخدم دي" else "Use this") }
                    }
                }
            }
            if (state.preview != DubPreview.IDLE) {
                if (state.preview == DubPreview.PREPARING && geminiStage == null && state.localAnalysis == null) Text(if (ar) "جارٍ تجهيز عيّنة من النص المحفوظ…" else "Preparing a sample from the saved text…",
                    style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
                OutlinedButton(onClick = onStopPreview, modifier = Modifier.fillMaxWidth().testTag("dubbing.stopPreview")) {
                    Text(if (state.localAnalysis != null) (if (ar) "إلغاء التحليل" else "Cancel analysis") else if (ar) "إيقاف المعاينة" else "Stop preview")
                }
            } else {
                OutlinedButton(onClick = { if (gemini) onGeminiPreview(geminiOptions)
                    else if (neuralLocal && egyptianModel != null) resolved?.let { onEgyptianPreview?.invoke(egyptianModel!!, it, multiple, null) }
                    else if (multiple) resolved?.let { onLocalPreview(it, null) } else resolved?.let(onPreview) }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth().testTag("dubbing.preview")) {
                    Text(if (gemini && state.gemini.direction == null) {
                        if (ar) "حلّل المقطع واسمع معاينة" else "Analyze and preview"
                    } else if (multiple) (if (ar) "اسمع معاينة متعددة المتحدثين" else "Preview the cast") else if (ar) "اسمع معاينة قصيرة" else "Listen to a short preview")
                }
            }
            Button(onClick = { if (gemini) onGeminiSave(geminiOptions)
                else if (neuralLocal && egyptianModel != null) resolved?.let { onEgyptianSave?.invoke(egyptianModel!!, it, multiple, onlineWording) }
                else if (neuralLocal && onNeuralSave != null) resolved?.let { onNeuralSave(it, multiple, onlineWording) }
                else if (multiple) resolved?.let(onLocalSave) else resolved?.let(onSave) }, enabled = enabled,
                modifier = Modifier.fillMaxWidth().testTag("dubbing.save")) {
                Text(if (ar) "ابدأ الدبلجة" else "Start dubbing")
            }
        }
        if (provider == DubProvider.ANDROID) {
            val engineName = catalog?.engineLabel ?: catalog?.preferredEngine
            Text(if (ar) "أصوات محرّك Android المفضّل" else "Android speech engine", style = MaterialTheme.typography.titleMedium)
            engineName?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = V2.Accent) }
            Text(if (ar) "لو لهجة مش ظاهرة، ابحث في إعدادات الموبايل عن «تحويل النص إلى كلام»، وراجع بيانات الأصوات في المحرّك المفضّل. بعد التنزيل ارجع وحدّث القائمة."
                else "If an accent isn't listed, search phone settings for ‘Text-to-speech output’ and check the preferred engine's voice data. Refresh after downloading.",
                style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
            OutlinedButton(enabled = !working, onClick = onSettings, modifier = Modifier.fillMaxWidth().testTag("dubbing.settings")) {
                Text(if (ar) "إعدادات محرّك النطق" else "Speech engine settings")
            }
            if (catalog?.preferredEngine != null) {
                TextButton(enabled = !working, onClick = onInstall, modifier = Modifier.fillMaxWidth().testTag("dubbing.install")) {
                    Text(if (ar) "تنزيل بيانات الأصوات" else "Download voice data")
                }
            }
        }
        TextButton(enabled = ready && (!gemini || !geminiBusy), onClick = {
            allowNetwork = false
            geminiOptions = geminiOptions.copy(allowAudio = false, allowText = false)
            onRefresh()
        }, modifier = Modifier.fillMaxWidth().testTag("dubbing.refresh")) {
            Text(if (provider != DubProvider.ANDROID) (if (ar) "حدّث النص والإعدادات" else "Refresh text and settings")
                else (if (ar) "حدّث قائمة الأصوات" else "Refresh voices"))
        }
    }
    when (picker) {
        Picker.PROVIDER -> DubChoiceDialog(ar, providerTitle, "provider", DubProvider.entries.map { item ->
            Choice(item.id, providerLabel(item, ar), when (item) {
                DubProvider.ANDROID -> if (ar) "نفس الأصوات المثبّتة أو المتاحة في محرّك جهازك." else "Voices listed by your Android speech engine."
                DubProvider.AZURE -> if (ar) "سلمى وشاكر بالمصري، وأصوات تانية. يحتاج نت ومفتاح Speech." else "Egyptian Arabic and other voices. Needs internet and a Speech key."
                DubProvider.GEMINI -> if (ar) "أصوات تلقائية حسب المتحدث والنبرة. يحتاج مفتاح Gemini." else "Automatic casting and expressive delivery. Needs a Gemini API key."
                DubProvider.SUPERTONIC -> if (ar) "أصوات عصبية محلية · ٥ رجال و٥ نساء · تنزيل مرة واحدة." else "On-device neural voices · 5 men and 5 women · one-time download."
            })
        }, provider.id, { picker = null }) { id ->
            val next = DubProvider.entries.first { it.id == id }
            if (provider != next) {
                if (gemini && geminiOptions.allowModelFallback) onGeminiFallbackChange()
                selectedProvider = next; dialectOverride = null; voiceOverride = null; allowNetwork = false
                onChoiceChanged()
            }
            picker = null
        }
        Picker.LANGUAGE -> DubChoiceDialog(ar, languageTitle, "language",
            catalog?.languages.orEmpty().map { Choice(it, localeName(it, ar, false)) }, language, { picker = null }) {
            languageOverride = it; dialectOverride = null; voiceOverride = null; allowNetwork = false
            picker = null; onChoiceChanged()
        }
        Picker.DIALECT -> DubChoiceDialog(ar, dialectTitle, "dialect",
            dialects.map { tag ->
                val options = catalog?.forDialect(tag).orEmpty()
                val detail = if (azure) options.joinToString(" · ") { voiceLabel(it, ar) } else {
                    val readyCount = options.count { !it.network && !it.needsDownload }
                    if (ar) "$readyCount صوت جاهز على الجهاز" else "$readyCount ready on-device voices"
                }
                Choice(tag, localeName(tag, ar, true), detail)
            }, dialect, { picker = null }) {
            dialectOverride = it; voiceOverride = null; allowNetwork = false
            picker = null; onChoiceChanged()
        }
        Picker.VOICE -> DubChoiceDialog(ar, voiceTitle, "voice",
            listOf(Choice(AUTO_VOICE, auto, if (azure) {
                if (ar) "بيختار صوت من Azure لنفس اللهجة." else "Chooses an Azure voice for this accent."
            } else if (ar) "بيفضّل صوت جاهز على الجهاز لنفس اللهجة." else "Prefers a ready on-device voice for this accent."))
                + voices.map { Choice(it.id, voiceLabel(it, ar), voiceAvailability(it, ar)) }, voiceOverride ?: AUTO_VOICE,
            { picker = null }) {
            voiceOverride = it.takeIf(String::isNotEmpty)
            picker = null; onChoiceChanged()
        }
        Picker.CAST_VOICE -> {
            val speaker = state.localCast?.speakers?.firstOrNull { it.id == editSpeaker }
            if (speaker != null) DubChoiceDialog(ar, if (ar) "صوت المتحدث ${speaker.id}" else "Speaker ${speaker.id} voice", "cast.voice",
                voices.map { Choice(it.id, voiceLabel(it, ar), voiceAvailability(it, ar)) }, speaker.voiceId, { picker = null }) {
                onLocalVoiceChange(speaker.id, it); picker = null; editSpeaker = null
            }
        }
        null -> Unit
    }
    if (confirmReanalysis) AlertDialog(onDismissRequest = { confirmReanalysis = false },
        title = { Text(if (ar) "إعادة تحليل المتحدثين؟" else "Re-analyze speakers?") },
        text = { Text(if (ar) "هيستبدل التوزيع والتعديلات اليدوية الحالية عند نجاح التحليل الجديد." else "A successful new analysis replaces the current cast and manual choices.") },
        confirmButton = { TextButton(onClick = { confirmReanalysis = false; onLocalAnalyze(true) }) { Text(if (ar) "إعادة التحليل" else "Re-analyze") } },
        dismissButton = { TextButton(onClick = { confirmReanalysis = false }) { Text(if (ar) "إلغاء" else "Cancel") } })
}

@Composable
private fun DubSelector(id: String, title: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(V2.CardSoft)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .testTag("dubbing.$id").padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = V2.TextDim)
            Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = if (enabled) V2.Accent else V2.TextDim)
    }
}

@Composable
private fun DubChoiceDialog(ar: Boolean, title: String, type: String, choices: List<Choice>, current: String,
                            onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, confirmButton = {
        TextButton(onClick = onDismiss) { Text(if (ar) "رجوع" else "Back") }
    }, text = {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 304.dp).selectableGroup()) {
            items(choices, key = { it.id }) { choice ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .selectable(choice.id == current, role = Role.RadioButton) { onSelect(choice.id) }
                    .testTag("dubbing.$type.${choice.id.ifEmpty { "auto" }}").heightIn(min = 48.dp).padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = choice.id == current, onClick = null, modifier = Modifier.width(40.dp))
                    Column(Modifier.weight(1f)) {
                        Text(choice.label, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        choice.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = V2.TextDim) }
                    }
                }
            }
        }
    })
}

@Composable
private fun countdownSeconds(untilMs: Long, initial: Int): Int {
    if (untilMs <= 0) return initial
    val left by produceState(initial, untilMs) {
        while (true) {
            value = ((untilMs - System.currentTimeMillis() + 999) / 1000).toInt().coerceAtLeast(0)
            if (value == 0) break
            delay(250)
        }
    }
    return left
}

private fun isolate(value: String) = "\u2066$value\u2069"

private fun providerLabel(provider: DubProvider, ar: Boolean, selectedEgyptian: String? = null) = when (provider) {
    DubProvider.ANDROID -> if (ar) "أصوات Android" else "Android voices"
    DubProvider.AZURE -> if (ar) "صوت طبيعي · Azure Neural" else "Natural voice · Azure Neural"
    DubProvider.GEMINI -> if (ar) "دبلجة حسب المشهد · Gemini" else "Scene dubbing · Gemini"
    DubProvider.SUPERTONIC -> if (ar) "أصوات عصبية محلية · ${selectedEgyptian ?: "Supertonic"}" else "Offline neural voices · ${selectedEgyptian ?: "Supertonic"}"
}

private fun voiceLabel(voice: DubVoice, ar: Boolean) = (if (ar) voice.labelAr else voice.label) ?: isolate(voice.id)

private fun localeName(tag: String, ar: Boolean, region: Boolean): String {
    val locale = Locale.forLanguageTag(tag)
    val uiLocale = if (ar) Locale.forLanguageTag("ar") else Locale.ENGLISH
    val name = locale.getDisplayName(uiLocale).ifBlank { tag }
    if (!region) return name
    val generic = if (tag == locale.language) (if (ar) " (عام)" else " (generic)") else ""
    return "$name$generic · ${isolate(tag)}"
}

private fun voiceAvailability(voice: DubVoice, ar: Boolean): String = when {
    voice.needsDownload -> if (ar) "محتاج تنزيل" else "Download needed"
    voice.network -> if (ar) "يحتاج إنترنت" else "Needs internet"
    else -> if (ar) "جاهز على الجهاز" else "Ready on device"
}

/** The count is cue processing, not a guarantee of successful synthesis. Estimate only from observed progress. */
@Composable
private fun LocalProgressDetail(progress: DubProgress, ar: Boolean) {
    val started = remember { android.os.SystemClock.elapsedRealtime() }
    val initial = remember { progress.done }
    val lastMoved = remember(progress.done, progress.total) { android.os.SystemClock.elapsedRealtime() }
    var now by remember { mutableStateOf(started) }
    LaunchedEffect(Unit) {
        while (true) { delay(1_000); now = android.os.SystemClock.elapsedRealtime() }
    }
    val idle = ((now - lastMoved).coerceAtLeast(0) / 1000)
    val observed = progress.done - initial
    val seconds = (now - started).coerceAtLeast(1) / 1000.0
    if (idle >= 30 && progress.done < progress.total) {
        Text(if (ar) "آخر تقدم من $idle ثانية؛ في انتظار المحرك أو معالجة السطر." else "No progress for $idle seconds; waiting on the engine or cue processing.",
            style = MaterialTheme.typography.bodySmall, color = V2.Gold)
    } else if (observed >= 4 && seconds >= 2 && progress.done < progress.total) {
        val left = ((progress.total - progress.done) * seconds / observed / 60).toInt().coerceAtLeast(1)
        val perMinute = (observed * 60.0 / seconds).toInt()
        Text(if (ar) "سرعة تقريبية: $perMinute سطر/دقيقة · متبقي حوالي $left دقيقة" else "Approx. $perMinute cues/min · about $left min remaining",
            style = MaterialTheme.typography.bodySmall, color = V2.TextDim)
    }
}
