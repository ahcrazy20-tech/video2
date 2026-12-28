package com.ahcrazy.video2.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.ahcrazy.video2.core.media.BrowserAdMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.security.MessageDigest

private val Context.dataStore by preferencesDataStore("video2_prefs")

/** Preferences (DataStore) + secrets (Keystore-encrypted prefs) — port of @AppStorage + KeychainStore. */
class AppSettings(private val ctx: Context) {
    private object K {
        val LANG = stringPreferencesKey("lang")
        val APPEARANCE = stringPreferencesKey("ui.appearance")
        val DOWNLOAD_MAX_HEIGHT = intPreferencesKey("dl.maxHeight")
        // Scope this opt-in to the disclosed provider/regions; a changed provider needs a new opt-in.
        val SMART_SERVERS = booleanPreferencesKey("dl.smart.chocolatemoo.us-eu.v1")
        val STT_CONCURRENCY = intPreferencesKey("stt.concurrency")
        val ADBLOCK_ENABLED = stringPreferencesKey("adblock.enabled")
        val ADBLOCK_MODE = stringPreferencesKey("adblock.mode")
        val ADBLOCK_FILTER_VIDEO_ADS = stringPreferencesKey("adblock.filterVideoAds")
        val AZURE_REGION = stringPreferencesKey("azure.region")
        val BACKGROUND_PLAYBACK = booleanPreferencesKey("player.backgroundPlayback")
        val AUTO_PIP = booleanPreferencesKey("player.autoPip")
        val ORIGINAL_UNDER_DUB = intPreferencesKey("player.originalUnderDubPercent")
        val MUSIC_TRACK = booleanPreferencesKey("player.useSeparatedMusic")
        val OUTPUT_PROFILE = stringPreferencesKey("player.outputProfile")
        val USAGE_REPORT = booleanPreferencesKey("diag.dailyUsageReport")
        val CINEMATIC = booleanPreferencesKey("dub.cinematicEffects")
        val DUB_SCRIPT = booleanPreferencesKey("dub.scriptAdapt")
        val DUB_DIRECTOR = booleanPreferencesKey("dub.directorNotes")
        val GEMINI_LIVE_VOICE = booleanPreferencesKey("dub.geminiLiveVoice")
        val DUB_MEANING = booleanPreferencesKey("dub.meaningCheck")
        val TRANSCRIBE_CONSENSUS = booleanPreferencesKey("transcribe.secondOpinion")
        val CRASH_REPORTS = booleanPreferencesKey("diag.crashReports")
        fun resolver(type: ResolverType) = stringPreferencesKey("dl.external.${type.name.lowercase()}")
        fun model(purpose: String, provider: String) = stringPreferencesKey("model.$purpose.$provider")
    }

    internal val resolverEndpoints: Flow<Map<ResolverType, String>> = ctx.dataStore.data.map { preferences ->
        ResolverType.entries.mapNotNull { type -> preferences[K.resolver(type)]?.let { type to it } }.toMap()
    }
    internal suspend fun setResolverEndpoint(type: ResolverType, value: String) = ctx.dataStore.edit { it[K.resolver(type)] = value }

    val appearance: Flow<String> = ctx.dataStore.data.map { it[K.APPEARANCE] ?: "galaxy" }
    val lang: Flow<String> = ctx.dataStore.data.map { it[K.LANG] ?: "ar" }
    internal val smartServersAllowed = ctx.dataStore.data.map { it[K.SMART_SERVERS] ?: false }
    internal suspend fun setSmartServersAllowed(value: Boolean) = ctx.dataStore.edit { it[K.SMART_SERVERS] = value }

    val downloadMaxHeight: Flow<Int> = ctx.dataStore.data.map { it[K.DOWNLOAD_MAX_HEIGHT] ?: 0 }
    val sttConcurrency: Flow<Int> = ctx.dataStore.data.map { it[K.STT_CONCURRENCY] ?: 3 }
    val adBlockEnabled: Flow<Boolean> = ctx.dataStore.data.map { (it[K.ADBLOCK_ENABLED] ?: "true") == "true" }
    val adBlockMode: Flow<String> = ctx.dataStore.data.map { it[K.ADBLOCK_MODE] ?: "balanced" }
    internal val browserAdMode = ctx.dataStore.data.map {
        BrowserAdMode.fromPreferences((it[K.ADBLOCK_ENABLED] ?: "true") == "true", it[K.ADBLOCK_MODE])
    }.distinctUntilChanged()
    val adBlockFilterVideoAds: Flow<Boolean> = ctx.dataStore.data.map { (it[K.ADBLOCK_FILTER_VIDEO_ADS] ?: "true") == "true" }
    val azureRegion: Flow<String> = ctx.dataStore.data.map { it[K.AZURE_REGION] ?: "eastus" }

    /** Keep sound playing (with a media notification) when the user leaves the app. On by default. */
    val backgroundPlayback: Flow<Boolean> = ctx.dataStore.data.map { it[K.BACKGROUND_PLAYBACK] ?: true }
    /** Shrink the video into a small floating window when the user leaves the app. On by default. */
    val autoPip: Flow<Boolean> = ctx.dataStore.data.map { it[K.AUTO_PIP] ?: true }
    suspend fun setBackgroundPlayback(v: Boolean) = ctx.dataStore.edit { it[K.BACKGROUND_PLAYBACK] = v }
    /** Volume (percent) of the original sound while a dub speaks: 0 = muted, otherwise it stays faintly under the dub (music, effects). */
    val originalUnderDub: Flow<Int> = ctx.dataStore.data.map { (it[K.ORIGINAL_UNDER_DUB] ?: 12).coerceIn(0, 60) }
    suspend fun setOriginalUnderDub(percent: Int) = ctx.dataStore.edit { it[K.ORIGINAL_UNDER_DUB] = percent.coerceIn(0, 60) }
    /** Play the separated music-and-effects track under a dub when one was prepared for the video. On by default. */
    val useSeparatedMusic: Flow<Boolean> = ctx.dataStore.data.map { it[K.MUSIC_TRACK] ?: true }
    /** Loudness preset for the dub voice: auto (by connected output), headphones, phone speaker or TV. */
    val outputProfile: Flow<String> = ctx.dataStore.data.map { it[K.OUTPUT_PROFILE] ?: "auto" }
    suspend fun setOutputProfile(id: String) = ctx.dataStore.edit { it[K.OUTPUT_PROFILE] = id }
    /** One notification a day with each Gemini key's requests and how many keys still have quota. On by default. */
    val dailyUsageReport: Flow<Boolean> = ctx.dataStore.data.map { it[K.USAGE_REPORT] ?: true }
    suspend fun setDailyUsageReport(v: Boolean) = ctx.dataStore.edit { it[K.USAGE_REPORT] = v }
    /** Cinematic dub touches (room echo, mic distance, lip-sync nudge, loudness). Off leaves music, effects and tones exactly as they are. */
    val cinematicEffects: Flow<Boolean> = ctx.dataStore.data.map { it[K.CINEMATIC] ?: true }
    suspend fun setCinematicEffects(v: Boolean) = ctx.dataStore.edit { it[K.CINEMATIC] = v }
    /** Rewrite the translation as a spoken dubbing script before the voices (text requests only). */
    val dubScript: Flow<Boolean> = ctx.dataStore.data.map { it[K.DUB_SCRIPT] ?: true }
    suspend fun setDubScript(v: Boolean) = ctx.dataStore.edit { it[K.DUB_SCRIPT] = v }
    /** One acting direction per run of lines (scene-aware delivery) sent to the Gemini voices as their style. Off keeps the twelve stock tones. */
    val dubDirector: Flow<Boolean> = ctx.dataStore.data.map { it[K.DUB_DIRECTOR] ?: true }
    suspend fun setDubDirector(v: Boolean) = ctx.dataStore.edit { it[K.DUB_DIRECTOR] = v }
    /** Gemini's live voices speak a dub's lines once the speech quota is spent (before Azure, Groq and Edge). Used only after they passed a real check. */
    val geminiLiveVoice: Flow<Boolean> = ctx.dataStore.data.map { it[K.GEMINI_LIVE_VOICE] ?: true }
    suspend fun setGeminiLiveVoice(v: Boolean) = ctx.dataStore.edit { it[K.GEMINI_LIVE_VOICE] = v }
    /** Compare each spoken line with the source line and repair lines whose meaning drifted. */
    val dubMeaningCheck: Flow<Boolean> = ctx.dataStore.data.map { it[K.DUB_MEANING] ?: true }
    suspend fun setDubMeaningCheck(v: Boolean) = ctx.dataStore.edit { it[K.DUB_MEANING] = v }
    /** After Gemini transcribes a part, a second speech engine (when it has a key) hears it too and a text model settles the lines they heard differently. */
    val transcribeConsensus: Flow<Boolean> = ctx.dataStore.data.map { it[K.TRANSCRIBE_CONSENSUS] ?: true }
    suspend fun setTranscribeConsensus(v: Boolean) = ctx.dataStore.edit { it[K.TRANSCRIBE_CONSENSUS] = v }
    /** Optional automatic crash reports to the user's own Google project (off until they paste a service account and turn it on). */
    val crashReports: Flow<Boolean> = ctx.dataStore.data.map { it[K.CRASH_REPORTS] ?: false }
    suspend fun setCrashReports(v: Boolean) = ctx.dataStore.edit { it[K.CRASH_REPORTS] = v }
    fun crashAccount(): String? = secrets.getString("crash.serviceAccount", null)
    fun setCrashAccount(json: String?) {
        if (json.isNullOrBlank()) secrets.edit().remove("crash.serviceAccount").apply()
        else secrets.edit().putString("crash.serviceAccount", json.trim()).apply()
    }
    suspend fun setUseSeparatedMusic(v: Boolean) = ctx.dataStore.edit { it[K.MUSIC_TRACK] = v }
    suspend fun setAutoPip(v: Boolean) = ctx.dataStore.edit { it[K.AUTO_PIP] = v }

    suspend fun setAppearance(v: String) = ctx.dataStore.edit { it[K.APPEARANCE] = v }
    suspend fun setLang(v: String) = ctx.dataStore.edit { it[K.LANG] = v }
    suspend fun setDownloadMaxHeight(v: Int) = ctx.dataStore.edit { it[K.DOWNLOAD_MAX_HEIGHT] = v }
    suspend fun setSttConcurrency(v: Int) = ctx.dataStore.edit { it[K.STT_CONCURRENCY] = v.coerceIn(1, 4) }
    suspend fun setAdBlockEnabled(v: Boolean) = ctx.dataStore.edit { it[K.ADBLOCK_ENABLED] = v.toString() }
    suspend fun setAdBlockMode(v: String) = ctx.dataStore.edit { it[K.ADBLOCK_MODE] = v }
    suspend fun setAdBlockFilterVideoAds(v: Boolean) = ctx.dataStore.edit { it[K.ADBLOCK_FILTER_VIDEO_ADS] = v.toString() }
    suspend fun setAzureRegion(v: String) = ctx.dataStore.edit { it[K.AZURE_REGION] = v }
    suspend fun setModel(purpose: String, provider: String, model: String) =
        ctx.dataStore.edit { it[K.model(purpose, provider)] = model }
    fun modelFlow(purpose: String, provider: String): Flow<String?> =
        ctx.dataStore.data.map { it[K.model(purpose, provider)] }

    // ---- Secrets in Android-Keystore-encrypted storage (port of KeychainStore) ----
    private val secrets by lazy {
        val master = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            ctx, "video2_secrets", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
    /**
     * Keys of one provider are stored in the same `key.<id>` entry, one per line, so a key saved by an older version
     * (a single line) is read as a one-key list with no migration step.
     */
    fun getKeys(id: String): List<String> =
        secrets.getString("key.$id", null).orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    fun getKey(id: String): String? = getKeys(id).firstOrNull()
    fun hasKey(id: String): Boolean = getKey(id) != null
    /** Masked tails (never a whole key) so the user can tell saved keys apart. */
    fun keyHints(id: String): List<String> = getKeys(id).map { "••••" + it.takeLast(4) }
    fun keyCount(id: String): Int = getKeys(id).size
    private fun putKeys(id: String, keys: List<String>) {
        if (keys.isEmpty()) secrets.edit().remove("key.$id").apply()
        else secrets.edit().putString("key.$id", keys.joinToString("\n")).apply()
    }
    /** Saves [value]: replaces the stored key of a single-key provider, or adds to the list of a multi-key one. */
    fun setKey(id: String, value: String) {
        if (id in multiKeyProviders) addKeys(id, value) else {
            val k = value.trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return
            putKeys(id, listOf(k))
        }
    }
    /** Adds every non-blank line of [text] (keys pasted together) that is not saved yet; returns how many were new. */
    fun addKeys(id: String, text: String): Int {
        val have = getKeys(id)
        val fresh = text.lineSequence().flatMap { it.split(',', ';', ' ', '\t').asSequence() }.map { it.trim() }
            .filter { it.length >= 8 && it.none { c -> c.isWhitespace() } }.distinct().filter { it !in have }.take(MAX_KEYS_PER_PROVIDER).toList()
        if (fresh.isNotEmpty()) putKeys(id, (have + fresh).take(MAX_KEYS_PER_PROVIDER))
        return fresh.size
    }
    fun removeKeyAt(id: String, index: Int) {
        val have = getKeys(id)
        if (index in have.indices) putKeys(id, have.filterIndexed { i, _ -> i != index })
    }
    fun deleteKey(id: String) { secrets.edit().remove("key.$id").apply() }
    /** Providers that were removed from the app keep nothing behind. */
    fun purgeRetiredKeys() {
        val e = secrets.edit()
        retiredKeyIds.forEach { e.remove("key.$it") }
        e.apply()
    }

    // ---- App lock: store ONLY a SHA-256 hash (improvement over the iOS plain compare) ----
    fun setAppPassword(pw: String): Boolean {
        if (pw.trim().length < 4) return false
        secrets.edit().putString("app-password-hash", sha256(pw.trim())).apply()
        lockFlag.edit().putBoolean("set", true).apply()
        return true
    }
    fun hasAppPassword(): Boolean = secrets.contains("app-password-hash")
    fun checkAppPassword(pw: String): Boolean =
        secrets.getString("app-password-hash", null) == sha256(pw.trim())
    fun removeAppPassword() {
        secrets.edit().remove("app-password-hash").apply()
        lockFlag.edit().putBoolean("set", false).apply()
    }

    // A plain "is a password set" flag beside the encrypted hash. The first screen needs this answer, and opening the encrypted store
    // (Keystore key + Tink) takes a noticeable moment on the main thread; the hash itself stays encrypted, the flag only decides
    // whether the lock screen is shown.
    private val lockFlag by lazy { ctx.getSharedPreferences("app-lock-flag", Context.MODE_PRIVATE) }
    /** Whether a password is set, or null on the first start after an update (ask [refreshAppPasswordFlag] off the main thread). */
    fun appPasswordFlag(): Boolean? = lockFlag.takeIf { it.contains("set") }?.getBoolean("set", false)
    /** Reads the encrypted store (slow) and remembers the answer in the plain flag. Never call it on the main thread. */
    fun refreshAppPasswordFlag(): Boolean = hasAppPassword().also { lockFlag.edit().putBoolean("set", it).apply() }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }

    companion object {
        /** Gemini keys in the order the dubbing pipeline tries them: the main key, then the backups. */
        const val MAX_KEYS_PER_PROVIDER = 12
        /** Providers whose key list rotates when a key or model stops (429, quota, bad key). Groq and Gemini keep their own scheme. */
        val multiKeyProviders = setOf("deepgram", "azure", "assemblyai", "cohere", "cerebras", "sambanova", "nvidia", "openrouter", "zai", "googletts", "siliconflow", "cloudflare")
        /** Providers whose settings fields were deleted (no code in the app used them). */
        val retiredKeyIds = listOf("deepl", "lara", "sttai", "speechmatics", "cloudconvert", "ffmpegapi", "convertapi", "elevenlabs")
        /** Stage → provider ids, for grouping the key list. */
        val keyStages: List<Triple<String, String, List<String>>> = listOf(
            Triple("transcribe", "التفريغ الصوتي", listOf("deepgram", "assemblyai", "siliconflow")),
            Triple("translate", "الترجمة", listOf("cohere", "cerebras", "sambanova", "nvidia", "openrouter", "zai", "cloudflare")),
            Triple("dub", "الدبلجة", listOf("azure", "googletts")),
        )
        val geminiSlots = listOf("gemini") + (2..10).map { "gemini$it" }

        /** All API-key rows of SettingsView, id → official "get key" page. */
        val apiKeyRows: List<Triple<String, String, String>> = listOf(
            Triple("groq", "مفتاح Groq", "https://console.groq.com/keys"),
            Triple("gemini", "مفتاح Gemini", "https://aistudio.google.com/apikey"),
            *(2..10).map { Triple("gemini$it", "مفتاح Gemini $it (احتياطي)", "https://aistudio.google.com/apikey") }.toTypedArray(),
            Triple("openrouter", "مفتاح OpenRouter", "https://openrouter.ai/settings/keys"),
            Triple("cerebras", "مفتاح Cerebras", "https://cloud.cerebras.ai/platform"),
            Triple("sambanova", "مفتاح SambaNova", "https://cloud.sambanova.ai/apis"),
            Triple("nvidia", "مفتاح NVIDIA NIM", "https://build.nvidia.com/"),
            Triple("cloudflare", "مفتاح Cloudflare Workers AI", "https://dash.cloudflare.com/profile/api-tokens"),
            Triple("cohere", "مفتاح Cohere", "https://dashboard.cohere.com/api-keys"),
            Triple("zai", "مفتاح Z.ai (GLM)", "https://z.ai/manage-apikey/apikey-list"),
            Triple("assemblyai", "مفتاح AssemblyAI", "https://www.assemblyai.com/dashboard/signup"),
            Triple("siliconflow", "مفتاح SiliconFlow (نبرة المشاعر)", "https://cloud.siliconflow.com/account/ak"),
            Triple("deepgram", "مفتاح Deepgram", "https://console.deepgram.com/signup"),
            Triple("azure", "مفتاح Azure Speech", "https://portal.azure.com/#create/Microsoft.CognitiveServicesSpeechServices"),
            Triple("googletts", "مفتاح Google Cloud Text-to-Speech", "https://console.cloud.google.com/apis/credentials"),
        )
    }
}
