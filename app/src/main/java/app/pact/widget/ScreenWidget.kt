package app.pact.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.view.View
import android.widget.RemoteViews
import app.pact.MainActivity
import app.pact.R
import app.pact.ship.AllDevices
import app.pact.ship.AllDevicesDay
import app.pact.ship.shortDuration
import java.text.DateFormat
import java.util.Date

/**
 * Home-screen widget: today across every device, with time-pass against its limit.
 * Monochrome on purpose: the home screen is black and white, so weight and length carry it.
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
            val options = manager.getAppWidgetOptions(id)
            val height = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
            val compact = height in 1 until 120
            val views = RemoteViews(context.packageName, R.layout.widget_screen)
            fill(views, AllDevices.live(context), compact)
            val open = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN, OPEN_SCREEN_TIME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val tap = PendingIntent.getActivity(
                context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_root, tap)
            manager.updateAppWidget(id, views)
        }

        private fun fill(views: RemoteViews, day: AllDevicesDay?, compact: Boolean) {
            if (day == null) {
                views.setTextViewText(R.id.widget_total, "—")
                views.setTextViewText(R.id.widget_age, "")
                views.setTextViewText(R.id.widget_timepass, "Waiting for the first sync")
                views.setViewVisibility(R.id.widget_bar, View.GONE)
                views.setViewVisibility(R.id.widget_classes, View.GONE)
                views.setViewVisibility(R.id.widget_devices, View.GONE)
                return
            }
            views.setTextViewText(R.id.widget_label, if (day.isToday) "ALL DEVICES" else "ALL DEVICES · ${day.day}")
            views.setTextViewText(
                R.id.widget_age,
                if (day.fetchedAtMs > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(day.fetchedAtMs)) else "",
            )
            views.setTextViewText(R.id.widget_total, shortDuration(day.totalSeconds))

            val spent = day.timePassSeconds
            if (spent == null) {
                views.setViewVisibility(R.id.widget_timepass, View.GONE)
                views.setViewVisibility(R.id.widget_bar, View.GONE)
            } else {
                views.setViewVisibility(R.id.widget_timepass, View.VISIBLE)
                views.setViewVisibility(R.id.widget_bar, View.VISIBLE)
                views.setTextViewText(R.id.widget_timepass, timePassLine(spent, day.timePassLimitSeconds))
                val ratio = (spent / day.timePassLimitSeconds.coerceAtLeast(60.0)).coerceIn(0.0, 1.0)
                views.setProgressBar(R.id.widget_bar, 1000, (ratio * 1000).toInt(), false)
            }

            val others = day.classes.filter { it.id != "time-pass" && it.seconds >= 60 }
            views.setTextViewText(R.id.widget_classes, others.joinToString("  ·  ") { "${it.name} ${shortDuration(it.seconds)}" })
            views.setTextViewText(
                R.id.widget_devices,
                day.devices.joinToString("  ·  ") { "${it.label} ${shortDuration(it.seconds)}" },
            )
            val showDetail = if (compact) View.GONE else View.VISIBLE
            views.setViewVisibility(R.id.widget_classes, if (others.isEmpty()) View.GONE else showDetail)
            views.setViewVisibility(R.id.widget_devices, if (day.devices.isEmpty()) View.GONE else showDetail)
        }

        /** "Time-pass 45m of 1h", or "Time-pass 1h 20m · 20m over". The number is bold. */
        fun timePassLine(spent: Double, limit: Double): CharSequence {
            val text = SpannableStringBuilder("Time-pass  ")
            val start = text.length
            text.append(shortDuration(spent))
            text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (spent > limit) text.append("  ·  ${shortDuration(spent - limit)} over")
            else text.append(" of ${shortDuration(limit)}")
            return text
        }
    }
}
