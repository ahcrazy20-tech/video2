package com.ahcrazy.video2.data

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import com.ahcrazy.video2.MainActivity
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.core.model.TranslationPhase
import java.io.File

/** "Finished" notifications with the video's picture and a short summary, only when the app is not on screen. */
object JobNotifier {
    private const val CHANNEL = "job-results"

    private fun inForeground(context: Context): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun post(context: Context, id: Int, title: String, text: String, thumb: String?, playVideoId: String? = null) {
        if (inForeground(context)) return
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "نتائج الشغل", NotificationManager.IMPORTANCE_DEFAULT))
            val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (playVideoId != null) intent.setAction(com.ahcrazy.video2.data.dubbing.DubAutoResume.PLAY_ACTION).putExtra("videoId", playVideoId)
            val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val builder = Notification.Builder(context, CHANNEL).setContentTitle(title).setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true).setContentIntent(open)
            val bitmap = thumb?.let(::File)?.takeIf { it.isFile && it.length() < 6_000_000 }?.let {
                BitmapFactory.decodeFile(it.path, BitmapFactory.Options().apply { inSampleSize = 2 })
            }
            builder.setStyle(if (bitmap != null) Notification.BigPictureStyle().bigPicture(bitmap).setSummaryText(text)
                else Notification.BigTextStyle().bigText(text))
            manager.notify(id, builder.build())
        }
    }

    fun translationChanged(context: Context, before: TranslationJob?, now: TranslationJob, thumb: String?) {
        if (before == null || before.phase == now.phase) return
        val finished = before.phase != TranslationPhase.DONE && now.phase == TranslationPhase.DONE
        val failed = before.phase != TranslationPhase.FAILED && now.phase == TranslationPhase.FAILED
        if (finished) post(context, now.id.hashCode(), "الترجمة خلصت", "«${now.videoTitle}» ترجمتها جاهزة (${now.cueCount} سطر). افتحها وراجعها أو ادبلجها.", thumb)
        else if (failed) post(context, now.id.hashCode(), "الترجمة وقفت", "«${now.videoTitle}» ما كملتش${now.message?.let { ": $it" } ?: ""}. افتح التطبيق وجرّب تاني.", thumb)
    }

    fun dubFinished(context: Context, video: SavedVideo, skipped: Int) {
        com.ahcrazy.video2.data.dubbing.DubUpgrade.noteFinished(context, video.id)
        post(context, ("dubdone" + video.id).hashCode(), "الدبلجة خلصت",
            "«${video.title}» دبلجتها جاهزة" + if (skipped > 0) " (فيه $skipped سطر فاضل بصوته الأصلي)." else ". دوس وشغّلها.", video.thumbnailPath, playVideoId = video.id)
    }

    fun dubStopped(context: Context, video: SavedVideo, reason: String) {
        post(context, ("dubstop" + video.id).hashCode(), "الدبلجة وقفت",
            "«${video.title}» وقفت" + (if (reason.isNotBlank()) ": ${reason.lineSequence().first().take(140)}" else "") + ". افتح التطبيق وكمّل من آخر سطر.", video.thumbnailPath)
    }
}
