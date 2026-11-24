package dev.fieldnote

import android.app.PendingIntent
import android.appwidget.*
import android.content.*
import android.widget.RemoteViews

class CaptureWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val intent = Intent(context, QuickCaptureActivity::class.java).setAction("dev.fieldnote.RECORD")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val record = PendingIntent.getActivity(context, 3, intent, PendingIntent.FLAG_IMMUTABLE)
        val view = RemoteViews(context.packageName, R.layout.widget)
        view.setOnClickPendingIntent(R.id.widget_capture, record)
        manager.updateAppWidget(ids, view)
    }
}
