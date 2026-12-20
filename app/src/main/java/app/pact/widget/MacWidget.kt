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
import app.pact.ship.MacReport
import app.pact.ship.MacStatus

/**
 * Home-screen widget: the Mac's battery, internet, memory, CPU and disk, as the menu bar app
 * last sent them. Drawn as one picture by [MacCard]; every redraw works out from the current
 * time whether the reading is old. A tap fetches the latest.
 */
class MacWidget : AppWidgetProvider() {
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
            // Offline, the fetch fails: still redraw, so an old reading turns grey.
            inBackground(context) {
                val app = context.applicationContext
                if (!MacStatus.refresh(app)) updateAll(app)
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
        private const val STALE_MS = 2 * 60_000L
        private const val ACTION_REFRESH = "app.pact.MAC_REFRESH"

        private fun ids(context: Context): IntArray {
            val manager = AppWidgetManager.getInstance(context) ?: return IntArray(0)
            return manager.getAppWidgetIds(ComponentName(context, MacWidget::class.java))
        }

        /** True when at least one Mac widget is on a home screen. */
        fun isPlaced(context: Context): Boolean = ids(context).isNotEmpty()

        /** Fetches when the last fetch is over 2 minutes old and a widget is placed. Off the main thread. */
        fun refreshIfStale(context: Context) {
            if (!isPlaced(context)) return
            val cached = MacStatus.cached(context)
            if (cached == null || System.currentTimeMillis() - cached.fetchedAtMs > STALE_MS) MacStatus.refresh(context)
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
                height = 160
            }
            val density = context.resources.displayMetrics.density
            val report = MacStatus.cached(context)
            val now = System.currentTimeMillis()
            val picture = MacCard(now).render(report, (width * density).toInt(), (height * density).toInt(), density)
            val views = RemoteViews(context.packageName, R.layout.widget_mac)
            views.setImageViewBitmap(R.id.mac_image, picture)
            views.setContentDescription(R.id.mac_image, describe(report, now))
            val refresh = Intent(context, MacWidget::class.java).setAction(ACTION_REFRESH)
            val tap = PendingIntent.getBroadcast(
                context, 0, refresh, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.mac_root, tap)
            manager.updateAppWidget(id, views)
        }

        /** What the picture says, for TalkBack. */
        private fun describe(report: MacReport?, now: Long): String {
            if (report?.publishedAtMs == null) return "Mac: waiting for the Mac"
            val parts = listOfNotNull(
                report.battery?.let { "battery ${it.percent}%, ${batteryStateText(it)}" },
                report.network?.let { if (it.online) "online on ${networkName(it)}" else "offline" },
                report.memory?.let { "memory ${it.used * 100 / it.total}%" },
                report.cpu?.let { "CPU ${it.percent}%" },
                report.disk?.let { "${diskText(it.free)} free" },
            )
            val old = if (macStale(report, now)) ", last heard ${clockText(report.publishedAtMs, now)}" else ""
            return "Mac$old: " + parts.joinToString(", ")
        }
    }
}
