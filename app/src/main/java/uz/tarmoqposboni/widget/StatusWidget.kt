package uz.tarmoqposboni.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import uz.tarmoqposboni.R
import uz.tarmoqposboni.data.AppLocale
import uz.tarmoqposboni.monitor.MonitorState
import uz.tarmoqposboni.monitor.Notifications
import uz.tarmoqposboni.monitor.Texts

/** Bosh ekran vidjeti: holat bir qarashda. */
class StatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetManager.updateAppWidget(appWidgetIds, views(context))
    }

    companion object {
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, StatusWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }

        private fun views(context: Context): RemoteViews {
            val localized = AppLocale.wrap(context)
            val status = MonitorState.status.value
            val title = if (status.running) Texts.headline(localized, status.quality, status.net)
            else localized.getString(R.string.widget_off)
            val detail = if (status.running) Texts.short(localized, status)
            else localized.getString(R.string.widget_tap)
            val views = RemoteViews(context.packageName, R.layout.widget_status)
            views.setTextViewText(R.id.widget_title, title)
            views.setTextViewText(R.id.widget_detail, detail)
            views.setOnClickPendingIntent(R.id.widget_root, Notifications.openApp(context))
            return views
        }
    }
}
