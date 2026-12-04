package com.ahcrazy.video2.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class UpdateInfo(val versionCode: Long, val versionName: String, val notes: String, val apkUrl: String, val sizeBytes: Long,
                      /** SHA-256 the build published in its release notes (older releases have none). The download is checked against it. */
                      val sha256: String? = null)

/** The `sha256: <64 hex>` line a build adds to its release notes, or null. */
internal fun parseReleaseSha256(notes: String): String? =
    Regex("(?im)^\\s*sha-?256\\s*[:=]\\s*([0-9a-f]{64})\\s*$").find(notes)?.groupValues?.get(1)?.lowercase()

internal fun sha256Hex(file: File): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * In-app updater: asks GitHub Releases for the newest published APK, downloads it with progress and hands it to
 * the Android installer. Updates install over the old app only because every build is signed with the same key.
 */
class AppUpdater(private val ctx: Context) {
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val repo = "ahcrazy20-tech/video2"

    fun currentVersionCode(): Long {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }
    fun currentVersionName(): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    /** Returns the newer release, or null when already up to date. Throws on network errors. */
    fun check(): UpdateInfo? {
        val req = Request.Builder().url("https://api.github.com/repos/$repo/releases?per_page=10")
            .header("Accept", "application/vnd.github+json").build()
        val arr = http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("GitHub HTTP ${res.code}")
            org.json.JSONArray(res.body!!.string())
        }
        var best: UpdateInfo? = null
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val tag = r.optString("tag_name")
            val code = Regex("^android-v(\\d+)$").find(tag)?.groupValues?.get(1)?.toLongOrNull() ?: continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                if (a.optString("name").endsWith(".apk") && (best == null || code > best.versionCode))
                    best = UpdateInfo(code, "build $code", r.optString("body"), a.getString("browser_download_url"), a.optLong("size"),
                        parseReleaseSha256(r.optString("body")))
            }
        }
        return best?.takeIf { it.versionCode > currentVersionCode() }
    }

    fun download(info: UpdateInfo, onProgress: (Float) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "update-${info.versionCode}.apk")
        http.newCall(Request.Builder().url(info.apkUrl).build()).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("تحميل التحديث فشل (HTTP ${res.code})")
            val total = res.body!!.contentLength().takeIf { it > 0 } ?: info.sizeBytes
            var done = 0L
            res.body!!.byteStream().use { input -> out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n
                    if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f)) }
            } }
            // A cut-off download must never reach the installer: the length has to match what the server announced.
            if (total > 0 && done != total) { out.delete(); throw IllegalStateException("التحديث اتقطع في النص، حاول تاني") }
        }
        info.sha256?.let { expected ->
            if (sha256Hex(out) != expected) { out.delete(); throw IllegalStateException("الملف اللي اتنزل مش مطابق للنسخة المنشورة (SHA-256)، حاول تاني") }
        }
        return out
    }

    /** Opens the system installer. Returns false if the user first has to allow installs from this app. */
    fun install(apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}
