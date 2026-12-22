package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.data.KeepAlive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class SpeakerModelState(val running: Boolean = false, val done: Long = 0, val error: String? = null)

/**
 * The small speaker-voice model (WeSpeaker ResNet34, 26 MB, CC-BY-4.0) used to tell who speaks each line on the phone.
 * Optional download from Hugging Face; the file is only kept when its hash matches.
 */
internal object SpeakerModel {
    private const val URL = "https://huggingface.co/Wespeaker/wespeaker-voxceleb-resnet34-LM/resolve/f0c48c298fd835726c27956a5d617bad7115627e/voxceleb_resnet34_LM.onnx"
    const val SIZE = 26_530_309L
    private const val SHA256 = "7bb2f06e9df17cdf1ef14ee8a15ab08ed28e8d0ef5054ee135741560df2ec068"

    val state = MutableStateFlow(SpeakerModelState())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    fun file(context: Context) = File(File(context.applicationContext.filesDir, "speaker-model"), "voxceleb_resnet34_LM.onnx")
    fun isReady(context: Context) = file(context).length() == SIZE
    fun delete(context: Context) { file(context).parentFile?.deleteRecursively(); state.value = SpeakerModelState() }

    @Synchronized fun start(context: Context) {
        if (job?.isActive == true || isReady(context)) return
        val app = context.applicationContext
        state.value = SpeakerModelState(running = true)
        KeepAlive.acquire(app, "speaker-model", "بننزّل موديل المتكلمين")
        job = scope.launch {
            try { download(app) { state.value = SpeakerModelState(true, it) }; state.value = SpeakerModelState() }
            catch (e: CancellationException) { state.value = SpeakerModelState(); throw e }
            catch (e: Exception) { state.value = SpeakerModelState(error = e.message ?: e.javaClass.simpleName) }
            finally { KeepAlive.release(app, "speaker-model") }
        }
    }

    @Synchronized fun cancel() { job?.cancel() }

    private fun CoroutineScope.download(context: Context, progress: (Long) -> Unit) {
        val target = file(context).apply { parentFile?.mkdirs() }
        check(target.parentFile!!.usableSpace > SIZE + 100_000_000L) { "المساحة مش كفاية" }
        val part = File(target.path + ".part")
        val http = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
        val have = part.length().takeIf { it < SIZE } ?: 0L.also { part.delete() }
        val request = Request.Builder().url(URL).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            val resumed = response.code == 206
            var count = if (resumed) have else 0L
            FileOutputStream(part, resumed).use { out ->
                val input = response.body!!.byteStream()
                val buffer = ByteArray(128 * 1024)
                var shown = 0L
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    count += n
                    if (count > SIZE) throw IllegalStateException("ملف أكبر من المتوقع")
                    if (count - shown > 1_000_000L) { shown = count; progress(count) }
                }
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != SHA256) { part.delete(); throw IllegalStateException("الملف اتنزّل غلط، جرّب تاني") }
        check(part.renameTo(target)) { "ما قدرناش نحفظ الملف" }
        progress(SIZE)
    }
}
