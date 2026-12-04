package com.ahcrazy.video2.data

import android.content.Context
import android.os.Build
import com.ahcrazy.video2.BuildConfig
import com.ahcrazy.video2.core.util.DiagText
import com.ahcrazy.video2.core.util.ServiceAccountJwt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Optional automatic crash reports. Off by default. When the user turns it on and pastes their own Google service-account
 * file, the next launch after a crash sends one short, key-scrubbed record (error + first stack frames + app/phone model)
 * to the Firestore of THAT account's project. Nothing is sent without both, and never anything about videos or subtitles.
 */
object CrashReports {
    private fun pending(context: Context) = File(File(context.filesDir, "diag").also { it.mkdirs() }, "pending-crash.json")
    private val http by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build() }

    /** Called from the uncaught-exception handler: only writes a small file. */
    fun record(context: Context, thread: String, error: Throwable) {
        runCatching {
            val body = JSONObject().put("time", System.currentTimeMillis()).put("thread", thread)
                .put("error", DiagText.scrub(DiagText.describe(error, frames = 8)).take(1800))
                .put("app", "${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}").put("sdk", Build.VERSION.SDK_INT)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            pending(context).writeText(body.toString())
        }
    }

    /** Sends the stored crash (if any) when enabled and an account is saved. Returns a short status for the settings screen. */
    fun uploadPending(context: Context, settings: AppSettings): String? {
        val file = pending(context)
        if (!file.isFile) return null
        return runCatching {
            if (!runBlocking { settings.crashReports.first() }) return "off"
            val account = settings.crashAccount()?.let(ServiceAccountJwt::parse) ?: return "no-account"
            val token = accessToken(account)
            val crash = JSONObject(file.readText())
            fun str(v: String) = JSONObject().put("stringValue", v)
            val doc = JSONObject().put("fields", JSONObject()
                .put("time", JSONObject().put("integerValue", crash.optLong("time").toString()))
                .put("error", str(crash.optString("error"))).put("thread", str(crash.optString("thread")))
                .put("app", str(crash.optString("app"))).put("device", str(crash.optString("device")))
                .put("sdk", JSONObject().put("integerValue", crash.optInt("sdk").toString())))
            val req = Request.Builder()
                .url("https://firestore.googleapis.com/v1/projects/${account.projectId}/databases/(default)/documents/crashes")
                .header("Authorization", "Bearer $token")
                .post(doc.toString().toRequestBody("application/json".toMediaType())).build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) { DiagLog.log("crash", "report upload refused: HTTP ${r.code}"); return "http-${r.code}" }
            }
            file.delete()
            "sent"
        }.getOrElse { DiagLog.log("crash", "report upload failed", it); "failed" }
    }

    private fun accessToken(account: ServiceAccountJwt.Account): String {
        val jwt = ServiceAccountJwt.assertion(account, "https://www.googleapis.com/auth/datastore", System.currentTimeMillis() / 1000)
        val form = FormBody.Builder().add("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer").add("assertion", jwt).build()
        http.newCall(Request.Builder().url(account.tokenUri).post(form).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("token HTTP ${r.code}")
            return JSONObject(text).getString("access_token")
        }
    }
}
