package com.ahcrazy.video2.data.dubbing

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import com.ahcrazy.video2.data.offline.PinnedModel
import com.ahcrazy.video2.data.offline.downloadModel
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

private const val HABIBI = "https://huggingface.co/trklou/audio.cpp/resolve/4c220adc169f56a2012125aaab1ae821d790f6ca/habibi-egy/"
private const val VOICETUT = "https://huggingface.co/mohammedaly22/VoiceTut-TTS-GGUF/resolve/2570789589759d14a56e45e16ef48a990f92ea8f/"
private const val GIB = 1024L * 1024 * 1024

internal enum class EgyptianTtsModel(val id: String, val label: String, val assets: List<PinnedModel>, val voiceTut: Boolean) {
    HABIBI_EGY("habibi-egy-4c220adc", "Habibi EGY", listOf(
        PinnedModel(HABIBI + "habibi-egy-orig.gguf", 1_403_231_392L, "4bf92dc6f192dea643260f6b945ccca16c0fa4aa1124cc08fc76c8b98930f401"),
        PinnedModel(HABIBI + "vocab.txt", 11_983L, "ceed48f51f0211ffbb8b36007ead3c9b8698fbda9709f184fd712bd3dcd095c5")
    ), false),
    VOICETUT_Q8("voicetut-q8-25707895", "VoiceTut Q8", listOf(
        PinnedModel(VOICETUT + "voicetut-tts-q8_0.gguf", 1_350_264_224L, "995a1fc8973cf376b490231aa107bd22ab1f5da003e89d11ada48f6d5058f67a")
    ), true);

    val bytes: Long get() = assets.sumOf { it.bytes }
}

/** Same resumable, SHA-256-verified downloader used by the established offline models.
 * Installed model bytes are not bundled into the APK. Runtime and reference readiness are separate. */
internal class EgyptianTtsModels(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.noBackupFilesDir, "egyptian-tts-models")
    private val client = OkHttpClient.Builder().followSslRedirects(false)
        .connectTimeout(25, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    private fun dir(model: EgyptianTtsModel) = File(root, model.id)
    private fun target(model: EgyptianTtsModel, asset: PinnedModel) = File(dir(model), asset.url.substringAfterLast('/'))
    private fun part(model: EgyptianTtsModel, asset: PinnedModel) = File(target(model, asset).path + ".part")
    private fun ready(model: EgyptianTtsModel, asset: PinnedModel) =
        target(model, asset).let { it.isFile && it.length() == asset.bytes }

    fun ready(model: EgyptianTtsModel): Boolean = model.assets.all { ready(model, it) }
    fun downloaded(model: EgyptianTtsModel): Long = model.assets.sumOf {
        if (ready(model, it)) it.bytes else part(model, it).length().coerceAtMost(it.bytes)
    }

    fun weights(model: EgyptianTtsModel): File {
        check(ready(model)) { "Egyptian model not installed" }
        return target(model, model.assets.first())
    }

    // Conservative experimental gate, not a claim that inference has been proven at these limits.
    fun compatible(): Boolean {
        val manager = app.getSystemService(ActivityManager::class.java)
        val ram = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" && !manager.isLowRamDevice && ram.totalMem >= 8 * GIB
    }

    fun canOpen(): Boolean {
        if (!compatible()) return false
        val ram = ActivityManager.MemoryInfo().also(app.getSystemService(ActivityManager::class.java)::getMemoryInfo)
        return !ram.lowMemory && ram.availMem >= maxOf(4 * GIB, ram.threshold + GIB)
    }

    fun download(model: EgyptianTtsModel, signal: CancellationSignal, progress: (Long) -> Unit) = synchronized(transferLock) {
        check(compatible()) { "Egyptian TTS requires an arm64 device and at least 8 GiB RAM" }
        val folder = dir(model)
        check(folder.isDirectory || folder.mkdirs())
        check(folder.usableSpace >= model.bytes - downloaded(model) + 256 * 1024 * 1024) { "Not enough free space" }
        var done = 0L
        for (asset in model.assets) {
            signal.throwIfCanceled()
            if (!ready(model, asset)) {
                downloadModel(client, asset, part(model, asset), target(model, asset), signal) { progress(done + it) }
            }
            done += asset.bytes
            progress(done)
        }
    }

    // Caller must ensure no synthesis session is open for this model.
    fun delete(model: EgyptianTtsModel): Boolean = synchronized(transferLock) { dir(model).deleteRecursively() }

    companion object { private val transferLock = Any() }
}
