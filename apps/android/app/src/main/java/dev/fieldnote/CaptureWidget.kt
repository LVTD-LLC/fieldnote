package dev.fieldnote

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.RemoteViews

class CaptureWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, views(context))
    }

    companion object {
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, CaptureWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }

        private fun views(context: Context): RemoteViews {
            val book = context.applicationContext as Notebook
            val active = book.active
            val hasMic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val intent = Intent(context, CaptureService::class.java)
            val flags = PendingIntent.FLAG_IMMUTABLE
            val tap = when {
                active != null -> {
                    // Keep the identity of this stop button tied to the recording it shows.
                    intent.action = "stop"
                    intent.data = Uri.parse("fieldnote://recordings/$active")
                    PendingIntent.getService(context, 3, intent, flags)
                }
                hasMic -> PendingIntent.getForegroundService(context, 3, intent, flags)
                else -> {
                    val permission = Intent(context, WidgetPermissionActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    PendingIntent.getActivity(context, 3, permission, flags)
                }
            }
            val label = when {
                active == null -> R.string.widget_record
                book.automaticSession -> R.string.widget_end_auto
                else -> R.string.widget_stop
            }
            return RemoteViews(context.packageName, R.layout.widget).apply {
                setTextViewText(R.id.widget_label, context.getString(label))
                setImageViewResource(R.id.widget_icon, if (active != null) R.drawable.widget_stop else R.drawable.mic)
                setContentDescription(R.id.widget_capture, context.getString(label))
                setOnClickPendingIntent(R.id.widget_capture, tap)
            }
        }
    }
}
