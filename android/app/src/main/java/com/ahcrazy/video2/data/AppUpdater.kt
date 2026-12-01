package com.ahcrazy.video2.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** A newer build published as a GitHub Release. */
data class UpdateInfo(val tag: String, val versionCode: Int, val name: String, val notes: String, val apkUrl: String, val apkSize: Long)

sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data object UpToDate : UpdateCheck
    data class Failed(val message: String) : UpdateCheck
}

/**
 * In-app updater. CI publishes every main build as a GitHub Release tagged `android-<versionCode>`
 * with the APK attached; we compare that number with the installed versionCode.
 */
object AppUpdater {
    const val REPO = "ahcrazy20-tech/video2"
    private const val TAG_PREFIX = "android-"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    /** `android-57` → 57; anything else → null. */
    fun versionCodeFromTag(tag: String): Int? =
        if (tag.startsWith(TAG_PREFIX)) tag.removePrefix(TAG_PREFIX).toIntOrNull() else null

    fun isNewer(remote: Int, installed: Int) = remote > installed

    fun installedVersionCode(ctx: Context): Int {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
    }

    fun installedVersionName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    suspend fun check(ctx: Context): UpdateCheck = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
                .header("Accept", "application/vnd.github+json").build()
            http.newCall(req).execute().use { r ->
                if (r.code == 404) return@withContext UpdateCheck.UpToDate
                if (!r.isSuccessful) return@withContext UpdateCheck.Failed("HTTP ${r.code}")
                val j = JSONObject(r.body!!.string())
                val tag = j.getString("tag_name")
                val code = versionCodeFromTag(tag) ?: return@withContext UpdateCheck.UpToDate
                if (!isNewer(code, installedVersionCode(ctx))) return@withContext UpdateCheck.UpToDate
                val assets = j.getJSONArray("assets")
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name").endsWith(".apk")) {
                        return@withContext UpdateCheck.Available(UpdateInfo(
                            tag, code, j.optString("name", tag), j.optString("body", ""),
                            a.getString("browser_download_url"), a.optLong("size", -1)))
                    }
                }
                UpdateCheck.Failed("no APK in release $tag")
            }
        } catch (e: Exception) { UpdateCheck.Failed(e.message ?: e.javaClass.simpleName) }
    }

    /** Downloads the APK into cache/updates, reporting progress 0..1 (or -1 if size unknown). */
    suspend fun download(ctx: Context, info: UpdateInfo, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "video2-${info.versionCode}.apk")
        http.newCall(Request.Builder().url(info.apkUrl).build()).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val body = r.body!!
            val total = body.contentLength().takeIf { it > 0 } ?: info.apkSize
            var done = 0L
            body.byteStream().use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        onProgress(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f)
                    }
                }
            }
        }
        out
    }

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** Opens the "Install unknown apps" screen for this app. */
    fun openInstallPermissionSettings(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
