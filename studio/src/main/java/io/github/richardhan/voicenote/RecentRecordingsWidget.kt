package io.github.richardhan.voicenote

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.view.View
import android.widget.RemoteViews
import java.util.concurrent.Executors

private const val pageAction = "io.github.richardhan.voicenote.WIDGET_PAGE"
private val rows = intArrayOf(R.id.recent_1, R.id.recent_2, R.id.recent_3, R.id.recent_4)
private val widgetUpdates = Executors.newSingleThreadExecutor()

class RecentRecordingsWidget : AppWidgetProvider() {
	override fun onReceive(context: Context, intent: Intent) {
		if (intent.action != pageAction && intent.action != AppWidgetManager.ACTION_APPWIDGET_UPDATE) {
			super.onReceive(context, intent)
			return
		}
		val manager = AppWidgetManager.getInstance(context)
		val ids = manager.getAppWidgetIds(ComponentName(context, RecentRecordingsWidget::class.java))
		val target = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
		val delta = intent.getIntExtra("delta", 0).coerceIn(-1, 1)
		val pending = goAsync()
		widgetUpdates.execute {
			try {
				val library = (context.applicationContext as StudioApplication).library
				val files = library.files
				val settings = context.getSharedPreferences("widget_pages", Context.MODE_PRIVATE)
				for (id in ids) {
					if (target != -1 && target != id) continue
					val page = (settings.getInt(id.toString(), 0) + delta).coerceIn(0, (files.size - 1).coerceAtLeast(0) / rows.size)
					settings.edit().putInt(id.toString(), page).apply()
					val views = RemoteViews(context.packageName, R.layout.recent_recordings_widget)
					val open = PendingIntent.getActivity(context, 0, Intent(context, StudioActivity::class.java).setAction(OPEN_LIBRARY), PendingIntent.FLAG_IMMUTABLE)
					views.setOnClickPendingIntent(R.id.recent_heading, open)
					for ((offset, row) in rows.withIndex()) {
						val file = files.getOrNull(page * rows.size + offset)
						views.setViewVisibility(row, if (file != null || (offset == 0 && files.isEmpty())) View.VISIBLE else View.GONE)
						val label = if (file == null) context.getString(R.string.empty) else {
							val favorite = if (library.catalog.value(file, "favorite") == "1") "★ " else ""
							val duration = recordingDurationMs(file)?.let { formatClipTime(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
							favorite + library.catalog.title(file) + "\n" + listOfNotNull(duration, Formatter.formatShortFileSize(context, file.length())).joinToString(" · ")
						}
						views.setTextViewText(row, label)
						views.setOnClickPendingIntent(row, open)
					}
					for ((button, change) in listOf(R.id.page_previous to -1, R.id.page_refresh to 0, R.id.page_next to 1)) {
						val turn = Intent(context, RecentRecordingsWidget::class.java).setAction(pageAction)
							.setData(android.net.Uri.parse("studio-widget://page/$id/$change"))
							.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra("delta", change)
						views.setOnClickPendingIntent(button, PendingIntent.getBroadcast(context, 0, turn, PendingIntent.FLAG_IMMUTABLE))
					}
					manager.updateAppWidget(id, views)
				}
			} finally { pending.finish() }
		}
	}

	override fun onDeleted(context: Context, appWidgetIds: IntArray) {
		val edit = context.getSharedPreferences("widget_pages", Context.MODE_PRIVATE).edit()
		appWidgetIds.forEach { edit.remove(it.toString()) }
		edit.apply()
	}
}
