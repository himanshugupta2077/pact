package app.pact.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import app.pact.MainActivity
import app.pact.R
import app.pact.ship.AllDevices
import app.pact.ship.shortDuration

/**
 * Home-screen widget: today's total across every device, then each device, then each class.
 * A tap on a class opens its sub-buckets; a tap anywhere else opens the screen-time page.
 * Monochrome on purpose: the home screen is black and white, so weight and size carry it.
 * Pact pushes a new picture after each upload (every 5 minutes); the widget never polls.
 */
class ScreenWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        inBackground(context) {
            val app = context.applicationContext
            for (id in ids) render(app, manager, id)
            refreshIfStale(app)
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        inBackground(context) { render(context.applicationContext, manager, id) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TOGGLE) {
            val path = intent.data?.pathSegments.orEmpty()
            val id = path.getOrNull(0)?.toIntOrNull() ?: return
            val classId = path.getOrNull(1) ?: return
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val key = OPEN_KEY + id
            val edit = prefs.edit()
            if (prefs.getString(key, null) == classId) edit.remove(key) else edit.putString(key, classId)
            edit.apply()
            inBackground(context) {
                val app = context.applicationContext
                AppWidgetManager.getInstance(app)?.let { render(app, it, id) }
            }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        ids.forEach { edit.remove(OPEN_KEY + it) }
        edit.apply()
    }

    /** Usage queries and the network stay off the main thread. */
    private fun inBackground(context: Context, work: () -> Unit) {
        val pending = goAsync()
        Thread {
            try {
                runCatching(work)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        private const val STALE_MS = 10 * 60_000L
        private const val ACTION_TOGGLE = "app.pact.SCREEN_TOGGLE"
        private const val PREFS = "pact_screen_widget"
        private const val OPEN_KEY = "open_"
        /** Kept free at the bottom, since a launcher's reported height can be a little generous. */
        private const val SLACK_DP = 4f
        const val EXTRA_OPEN = "app.pact.OPEN"
        const val OPEN_SCREEN_TIME = "screen-time"

        /** Fetches the other devices when the last fetch is over 10 minutes old. Off the main thread. */
        fun refreshIfStale(context: Context) {
            val cached = AllDevices.cached(context)
            if (cached == null || !cached.isToday || System.currentTimeMillis() - cached.fetchedAtMs > STALE_MS) {
                AllDevices.refresh(context)
            }
        }

        /** Redraws from the live phone usage and the cached other devices. Off the main thread. */
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, ScreenWidget::class.java))
            for (id in ids) render(context, manager, id)
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_screen)
            // The launcher reuses the last view, so rows from the last draw must go first.
            views.removeAllViews(R.id.widget_rows)
            val day = AllDevices.live(context)
            if (day == null) {
                views.setTextViewText(R.id.widget_total, "—")
                views.setTextViewText(R.id.widget_note, "Waiting for the first sync")
                views.setViewVisibility(R.id.widget_note, View.VISIBLE)
            } else {
                views.setTextViewText(R.id.widget_total, shortDuration(day.totalSeconds))
                views.setTextViewText(R.id.widget_note, day.day)
                views.setViewVisibility(R.id.widget_note, if (day.isToday) View.GONE else View.VISIBLE)
                val open = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(OPEN_KEY + id, null)
                for (row in screenRows(day, open, room(context, manager, id), heights(context))) {
                    views.addView(R.id.widget_rows, rowView(context, id, row))
                }
            }
            val openApp = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN, OPEN_SCREEN_TIME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val tap = PendingIntent.getActivity(
                context, 0, openApp, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_root, tap)
            manager.updateAppWidget(id, views)
        }

        private fun rowView(context: Context, widgetId: Int, row: ScreenRow): RemoteViews {
            val layout = when (row.kind) {
                ScreenRow.Kind.DEVICE -> R.layout.widget_screen_device
                ScreenRow.Kind.DIVIDER -> return RemoteViews(context.packageName, R.layout.widget_screen_divider)
                ScreenRow.Kind.CLASS -> R.layout.widget_screen_class
                ScreenRow.Kind.SUB -> R.layout.widget_screen_sub
            }
            val view = RemoteViews(context.packageName, layout)
            view.setTextViewText(R.id.row_name, row.name)
            view.setTextViewText(R.id.row_time, shortDuration(row.seconds))
            when (row.kind) {
                ScreenRow.Kind.CLASS -> {
                    view.setViewVisibility(R.id.row_chevron, if (row.canOpen) View.VISIBLE else View.INVISIBLE)
                    view.setImageViewResource(
                        R.id.row_chevron,
                        if (row.open) R.drawable.widget_chevron_open else R.drawable.widget_chevron_closed,
                    )
                    if (row.canOpen) view.setOnClickPendingIntent(R.id.row_root, toggle(context, widgetId, row.id))
                }
                // A tap on an open class's lines closes it, so a near miss never opens the app.
                ScreenRow.Kind.SUB -> view.setOnClickPendingIntent(R.id.row_root, toggle(context, widgetId, row.classId))
                else -> Unit
            }
            return view
        }

        private fun toggle(context: Context, widgetId: Int, classId: String): PendingIntent {
            // The data makes each widget and class its own PendingIntent.
            val intent = Intent(context, ScreenWidget::class.java)
                .setAction(ACTION_TOGGLE)
                .setData(Uri.parse("pact://screen-widget/$widgetId/$classId"))
            return PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun dp(context: Context, dimen: Int): Float =
            context.resources.getDimension(dimen) / context.resources.displayMetrics.density

        private fun heights(context: Context) = RowHeights(
            device = dp(context, R.dimen.widget_device_row),
            divider = dp(context, R.dimen.widget_divider),
            klass = dp(context, R.dimen.widget_class_row),
            sub = dp(context, R.dimen.widget_sub_row),
        )

        /** The height left under the total, in dp. Portrait: the tallest height the launcher gives. 0 when unknown. */
        private fun room(context: Context, manager: AppWidgetManager, id: Int): Float {
            val height = manager.getAppWidgetOptions(id)?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
            if (height <= 0) return 0f
            val taken = 2 * dp(context, R.dimen.widget_pad_vertical) + dp(context, R.dimen.widget_total_height) + 2f + SLACK_DP
            return (height - taken).coerceAtLeast(1f)
        }
    }
}
