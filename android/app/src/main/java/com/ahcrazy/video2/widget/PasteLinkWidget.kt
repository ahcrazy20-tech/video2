package com.ahcrazy.video2.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.ahcrazy.video2.MainActivity
import com.ahcrazy.video2.R

/** Home-screen button: opens Kadr, reads the copied link and starts the download or capture. */
class PasteLinkWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val open = PendingIntent.getActivity(context, 61, pasteIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        for (id in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_paste_link)
            views.setOnClickPendingIntent(R.id.widget_root, open)
            manager.updateAppWidget(id, views)
        }
    }
}

internal const val ACTION_PASTE_LINK = "com.ahcrazy.video2.PASTE_LINK"

internal fun pasteIntent(context: Context): Intent = Intent(context, MainActivity::class.java)
    .setAction(ACTION_PASTE_LINK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
