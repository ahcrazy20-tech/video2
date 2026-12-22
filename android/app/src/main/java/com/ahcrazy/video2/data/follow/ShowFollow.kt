package com.ahcrazy.video2.data.follow

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ahcrazy.video2.MainActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class Followed(val url: String, val seen: Set<String>)

/**
 * Followed show pages, YouTube playlists/channels and RSS feeds. Twice a day they are read, and a notification says a
 * new episode is out; tapping it hands the link to the app (the same way as a shared link). It does not download alone.
 */
internal object ShowFollow {
    const val MAX = 8
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
    private fun prefs(context: Context) = context.getSharedPreferences("show-follow", Context.MODE_PRIVATE)

    @Synchronized fun list(context: Context): List<Followed> = runCatching {
        val arr = JSONArray(prefs(context).getString("list", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val seen = o.getJSONArray("seen")
            Followed(o.getString("url"), (0 until seen.length()).map { seen.getString(it) }.toSet())
        }
    }.getOrDefault(emptyList())

    @Synchronized private fun save(context: Context, items: List<Followed>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("url", it.url).put("seen", JSONArray(it.seen.toList().takeLast(600)))) }
        prefs(context).edit().putString("list", arr.toString()).apply()
    }

    private fun fetch(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) Mobile Safari/537.36").build()
        http.newCall(request).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
            val source = res.body?.source() ?: return ""
            source.request(3_000_000L)
            return source.buffer.snapshot().utf8()
        }
    }

    /** Every episode link the page or feed shows now. Blocking. */
    fun read(url: String): List<String> {
        val youtube = "youtube.com" in url
        val feed = EpisodeLinks.youtubeFeed(url)
            ?: if (youtube) EpisodeLinks.youtubeChannelId(fetch(url))?.let { "https://www.youtube.com/feeds/videos.xml?channel_id=$it" } else null
        val body = fetch(feed ?: url)
        return if (EpisodeLinks.isFeed(body)) EpisodeLinks.feedLinks(body) else EpisodeLinks.pageLinks(body, url)
    }

    /** Adds [url]; what it shows today counts as already seen. Blocking. Returns how many episodes were found. */
    fun add(context: Context, url: String): Int {
        val found = read(url)
        if (found.isEmpty()) throw IllegalStateException("no episodes")
        synchronized(this) { save(context, (list(context).filter { it.url != url } + Followed(url, found.toSet())).takeLast(MAX)) }
        schedule(context)
        return found.size
    }

    @Synchronized fun remove(context: Context, url: String) = save(context, list(context).filter { it.url != url })

    /** Reads every followed page and notifies about links not seen before. Returns how many were new. Blocking. */
    fun check(context: Context): Int {
        var fresh = 0
        list(context).forEach { show ->
            val found = runCatching { read(show.url) }.getOrNull() ?: return@forEach
            val new = found.filter { it !in show.seen }
            if (new.isEmpty()) return@forEach
            synchronized(this) {
                save(context, list(context).map { if (it.url == show.url) it.copy(seen = it.seen + new) else it })
            }
            fresh += new.size
            notify(context, show.url, new)
        }
        return fresh
    }

    private fun notify(context: Context, show: String, new: List<String>) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("new-episodes", "حلقات جديدة", NotificationManager.IMPORTANCE_DEFAULT))
        val first = new.first()
        val id = ("follow$show").hashCode()
        val open = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, first)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = (if (new.size > 1) "${new.size} حلقات جديدة: " else "حلقة جديدة: ") + first
        runCatching {
            manager.notify(id, Notification.Builder(context, "new-episodes").setContentTitle("فيه جديد في مسلسل بتتابعه")
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true).setContentIntent(open).build())
        }
    }

    /** A quiet check about twice a day while anything is followed. Alarms are lost on reboot, so the app re-arms on start. */
    fun schedule(context: Context) {
        val app = context.applicationContext
        if (list(app).isEmpty()) return
        runCatching {
            app.getSystemService(AlarmManager::class.java).setInexactRepeating(AlarmManager.RTC,
                System.currentTimeMillis() + AlarmManager.INTERVAL_HOUR, AlarmManager.INTERVAL_HALF_DAY,
                PendingIntent.getBroadcast(app, 62, Intent(app, ShowFollowReceiver::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
    }
}

class ShowFollowReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try { ShowFollow.check(context.applicationContext) } catch (_: Exception) { } finally { pending.finish() }
        }.start()
    }
}
