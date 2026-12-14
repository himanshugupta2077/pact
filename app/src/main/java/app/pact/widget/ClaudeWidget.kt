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
import app.pact.R
import app.pact.ship.ClaudeReport
import app.pact.ship.ClaudeUsage

/**
 * Home-screen widget: Claude Code usage for each account, drawn like the Mac's Claude tile.
 * RemoteViews cannot draw the strips, so the whole card is one picture. Every redraw works
 * from the current time, since the now line moves. A tap on an account turns its box over
 * to its graph, and back, and fetches the Mac's latest reading once the last is a minute old.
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
        if (intent.action == ACTION_FLIP) {
            val name = intent.data?.lastPathSegment ?: return
            inBackground(context) {
                val app = context.applicationContext
                ClaudeUsage.flip(app, name)
                updateAll(app)
                val cached = ClaudeUsage.cached(app)
                if (cached == null || System.currentTimeMillis() - cached.fetchedAtMs > FLIP_STALE_MS) ClaudeUsage.refresh(app)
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
        private const val FLIP_STALE_MS = 60_000L
        private const val ACTION_REFRESH = "app.pact.CLAUDE_REFRESH"
        private const val ACTION_FLIP = "app.pact.CLAUDE_FLIP"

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
            val card = ClaudeCard(System.currentTimeMillis(), graphs = ClaudeUsage.graphs(context))
            val picture = card.render(report, (width * density).toInt(), (height * density).toInt(), density)
            val views = RemoteViews(context.packageName, R.layout.widget_claude)
            views.setImageViewBitmap(R.id.claude_image, picture)
            views.setContentDescription(R.id.claude_image, describe(report))
            val refresh = Intent(context, ClaudeWidget::class.java).setAction(ACTION_REFRESH)
            val tap = PendingIntent.getBroadcast(
                context, 0, refresh, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.claude_root, tap)
            // The picture is one view, so each box gets a clear one over it. They split the
            // widget in half, which is where two boxes meet.
            val rows = listOf(R.id.claude_tap_row_0, R.id.claude_tap_row_1)
            val columns = listOf(R.id.claude_tap_column_0, R.id.claude_tap_column_1)
            val targets = if (card.sideBySide) rows else columns
            views.setViewVisibility(R.id.claude_taps_row, if (card.sideBySide && card.boxes.isNotEmpty()) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.claude_taps_column, if (!card.sideBySide && card.boxes.isNotEmpty()) View.VISIBLE else View.GONE)
            targets.forEachIndexed { index, target ->
                val shown = index < card.boxes.size
                views.setViewVisibility(target, if (shown) View.VISIBLE else View.GONE)
                // An account with no reading has no graph: its tap refreshes.
                if (shown) views.setOnClickPendingIntent(target, card.boxes[index]?.let { flipTap(context, it) } ?: tap)
            }
            manager.updateAppWidget(id, views)
        }

        /** Each account's tap is its own intent: the name in the data keeps them apart. */
        private fun flipTap(context: Context, name: String): PendingIntent {
            val flip = Intent(context, ClaudeWidget::class.java).setAction(ACTION_FLIP).setData(Uri.parse("pact://claude/$name"))
            return PendingIntent.getBroadcast(context, 0, flip, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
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
