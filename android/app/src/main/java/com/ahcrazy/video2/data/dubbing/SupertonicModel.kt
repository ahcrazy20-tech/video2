package com.ahcrazy.video2.data.dubbing

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal class SupertonicFile(val path: String, val size: Long, val sha256: String)

/**
 * The offline voices (Supertone's Supertonic 3, OpenRAIL-M): an optional download of about 400 MB into app storage.
 * Pinned to one published revision, and every file is checked against its SHA-256 before it is used.
 */
internal object SupertonicModel {
    private const val BASE = "https://huggingface.co/Supertone/supertonic-3/resolve/724fb5abbf5502583fb520898d45929e62f02c0b/"
    val files = listOf(
        SupertonicFile("onnx/duration_predictor.onnx", 3700147L, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
        SupertonicFile("onnx/text_encoder.onnx", 36416150L, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
        SupertonicFile("onnx/vector_estimator.onnx", 256534781L, "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c"),
        SupertonicFile("onnx/vocoder.onnx", 101424195L, "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba"),
        SupertonicFile("onnx/tts.json", 8253L, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"),
        SupertonicFile("onnx/unicode_indexer.json", 277676L, "9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f"),
        SupertonicFile("voice_styles/M1.json", 291748L, "e35604687f5d23694b8e91593a93eec0e4eca6c0b02bb8ed69139ab2ea6b0a5b"),
        SupertonicFile("voice_styles/M2.json", 292055L, "b76cbf62bac707c710cf0ae5aba5e31eea1a6339a9734bfae33ab98499534a50"),
        SupertonicFile("voice_styles/M3.json", 290198L, "ea1ac35ccb91b0d7ecad533a2fbd0eec10c91513d8951e3b25fbba99954e159b"),
        SupertonicFile("voice_styles/M4.json", 291522L, "ca8eefad4fcd989c9379032ff3e50738adc547eeb5e221b82593a6d7b3bac303"),
        SupertonicFile("voice_styles/M5.json", 291469L, "dd22b92740314321f8ae11c5e87f8dd60d060f15dd3a632b5adf77f471f77af2"),
        SupertonicFile("voice_styles/F1.json", 292046L, "bbdec6ee00231c2c742ad05483df5334cab3b52fda3ba38e6a07059c4563dbc2"),
        SupertonicFile("voice_styles/F2.json", 292423L, "7c722c6a72707b1a77f035d67f0d1351ba187738e06f7683e8c72b1df3477fc6"),
        SupertonicFile("voice_styles/F3.json", 290794L, "12f6ef2573baa2defa1128069cb59f203e3ab67c92af77b42df8a0e3a2f7c6ab"),
        SupertonicFile("voice_styles/F4.json", 291808L, "c2fa764c1225a76dfc3e2c73e8aa4f70d9ee48793860eb34c295fff01c2e032b"),
        SupertonicFile("voice_styles/F5.json", 291479L, "45966e73316415626cf41a7d1c6f3b4c70dbc1ba2bee5c1978ef0ce33244fc8d"),
    )
    val totalBytes: Long get() = files.sumOf { it.size }

    fun dir(context: Context) = File(context.filesDir, "supertonic3")

    /** Files are only renamed into place after their hash matched, so name and size are enough here. */
    fun isReady(context: Context): Boolean = files.all { File(dir(context), it.path).length() == it.size }

    fun delete(context: Context) { dir(context).deleteRecursively() }

    /** Downloads what is missing, resuming half files. Blocking; [onProgress] gets bytes done. */
    fun download(context: Context, stop: () -> Unit, onProgress: (Long) -> Unit) {
        val root = dir(context)
        val missing = files.filter { File(root, it.path).length() != it.size }
        val need = missing.sumOf { it.size }
        root.mkdirs()
        check(root.usableSpace > need + 200_000_000L) { "المساحة مش كفاية" }
        val http = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
        var done = totalBytes - need
        for (file in missing) {
            val target = File(root, file.path).apply { parentFile?.mkdirs() }
            val part = File(target.path + ".part")
            if (part.length() >= file.size) part.delete()
            val have = part.length()
            val request = Request.Builder().url(BASE + file.path).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
                val resumed = response.code == 206
                var count = if (resumed) have else 0L
                java.io.FileOutputStream(part, resumed).use { out ->
                    val input = response.body!!.byteStream()
                    val buffer = ByteArray(128 * 1024)
                    var shown = 0L
                    while (true) {
                        stop()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        count += n
                        if (count > file.size) throw IllegalStateException("ملف أكبر من المتوقع")
                        if (count - shown > 2_000_000L) { shown = count; onProgress(done + count) }
                    }
                }
            }
            if (sha256(part) != file.sha256) { part.delete(); throw IllegalStateException("الملف اتنزّل غلط، جرّب تاني") }
            check(part.renameTo(target)) { "ما قدرناش نحفظ الملف" }
            done += file.size
            onProgress(done)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
