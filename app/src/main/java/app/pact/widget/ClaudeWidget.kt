package app.pact.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import app.pact.R
import app.pact.ship.ClaudeReport
import app.pact.ship.ClaudeUsage

/**
 * Home-screen widget: Claude Code usage for each account, drawn like the Mac's Claude tile.
 * RemoteViews cannot draw the strips, so the whole card is one picture. Every redraw works
 * from the current time, since the now line moves. A tap fetches the Mac's latest reading.
 */
class ClaudeWidget : AppWidgetProvider() {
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
        if (intent.action == ACTION_REFRESH) {
            // Offline, the fetch fails: still redraw, so the now line and passed resets catch up.
            inBackground(context) {
                val app = context.applicationContext
                if (!ClaudeUsage.refresh(app)) updateAll(app)
            }
            return
        }
        super.onReceive(context, intent)
    }

    /** Drawing and the network stay off the main thread. */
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
        private const val STALE_MS = 5 * 60_000L
        private const val ACTION_REFRESH = "app.pact.CLAUDE_REFRESH"

        private fun ids(context: Context): IntArray {
            val manager = AppWidgetManager.getInstance(context) ?: return IntArray(0)
            return manager.getAppWidgetIds(ComponentName(context, ClaudeWidget::class.java))
        }

        /** True when at least one Claude widget is on a home screen. */
        fun isPlaced(context: Context): Boolean = ids(context).isNotEmpty()

        /** Fetches when the last fetch is over 5 minutes old and a widget is placed. Off the main thread. */
        fun refreshIfStale(context: Context) {
            if (!isPlaced(context)) return
            val cached = ClaudeUsage.cached(context)
            if (cached == null || System.currentTimeMillis() - cached.fetchedAtMs > STALE_MS) ClaudeUsage.refresh(context)
        }

        /** Redraws from the cached reading at the current time. Off the main thread. */
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            for (id in ids(context)) render(context, manager, id)
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val options = manager.getAppWidgetOptions(id)
            // Portrait: the full width and the tallest height the launcher gives it.
            var width = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
            var height = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
            if (width <= 0 || height <= 0) {
                width = 320
                height = 240
            }
            val density = context.resources.displayMetrics.density
            val report = ClaudeUsage.cached(context)
            val picture = ClaudeCard(System.currentTimeMillis())
                .render(report, (width * density).toInt(), (height * density).toInt(), density)
            val views = RemoteViews(context.packageName, R.layout.widget_claude)
            views.setImageViewBitmap(R.id.claude_image, picture)
            views.setContentDescription(R.id.claude_image, describe(report))
            val refresh = Intent(context, ClaudeWidget::class.java).setAction(ACTION_REFRESH)
            val tap = PendingIntent.getBroadcast(
                context, 0, refresh, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.claude_root, tap)
            manager.updateAppWidget(id, views)
        }

        /** What the picture says, for TalkBack. */
        private fun describe(report: ClaudeReport?): String {
            val now = System.currentTimeMillis()
            val accounts = report?.accounts?.map { it.current(now) }.orEmpty()
            if (accounts.isEmpty()) return "Claude usage: waiting for the Mac"
            return accounts.joinToString(". ") { a ->
                a.message?.let { "${a.label}: $it" } ?: listOfNotNull(
                    a.session?.let { "5 hours ${percentLeftText(it.percent)}" },
                    a.week?.let { "week ${percentLeftText(it.percent)}" },
                    a.fable?.let { "Fable ${percentLeftText(it.percent)}" },
                ).joinToString(", ", prefix = "${a.label}: ")
            }
        }
    }
}
