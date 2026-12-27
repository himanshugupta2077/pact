package app.pact.life

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import app.pact.MainActivity
import app.pact.PactApp
import app.pact.R
import app.pact.widget.ScreenWidget
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The notifications: for an important date at 9 in the morning, as many days ahead as it asks
 * for, plus any it wants at another time; for a reminder, at its own time.
 *
 * Only the next one is ever set as an alarm; when it rings, Pact shows what is due and sets
 * the one after. Alarms are lost at a reboot and wrong after a clock or time-zone change, so
 * they are set again whenever Pact starts and when the clock changes. A reminder whose time
 * passed while the phone was off shows the next time Pact runs: for a date as long as the day
 * itself hasn't passed, for a reminder up to twelve hours late.
 */
object DateReminders {
    private const val TAG = "PactDates"
    private const val CHANNEL = "important_dates"
    private const val CHANNEL_REMINDERS = "reminders"
    private const val LATE_HOURS = 12L
    private const val ACTION_DUE = "app.pact.DATE_REMINDER"
    private const val SHOWN = "shown"

    /** One notification: [lead] before the date falls [on]. */
    data class Reminder(val date: ImportantDate, val on: LocalDate, val lead: Lead) {
        val at: LocalDateTime get() = on.minusDays(lead.days.toLong()).atTime(lead.time)
        val key: String get() = "${date.id}|$on|${lead.days}|${lead.time}"
    }

    /**
     * Every notification for the next times each one comes round, counted from yesterday: a
     * reminder missed overnight still counts, and a long lead can belong to the time after next.
     */
    fun all(dates: List<ImportantDate>, today: LocalDate): List<Reminder> = dates.flatMap { d ->
        generateSequence(d.next(today.minusDays(1))) { on -> if (d.repeat == Repeat.NEVER) null else d.next(on.plusDays(1)) }
            .take(3).toList()
            .flatMap { on -> d.leads().map { Reminder(d, on, it) } }
    }

    /** Late, but still worth showing: a date until its day is over, a reminder for twelve hours. */
    private fun fresh(r: Reminder, now: LocalDateTime): Boolean =
        if (r.date.isReminder) r.at.isAfter(now.minusHours(LATE_HOURS)) else !r.on.isBefore(now.toLocalDate())

    /** Reminders whose time has come and that weren't shown yet. */
    fun passed(dates: List<ImportantDate>, shown: Set<String>, now: LocalDateTime): List<Reminder> =
        all(dates, now.toLocalDate()).filter { !it.at.isAfter(now) && fresh(it, now) && it.key !in shown }

    /** What to show for [passed]: one notification per date, however many of its reminders were missed. */
    fun toShow(passed: List<Reminder>): List<Reminder> =
        passed.groupBy { it.date.id to it.on }.values.map { same -> same.maxBy { it.at } }.sortedBy { it.at }

    /** When the next reminder is due, after [now]. */
    fun next(dates: List<ImportantDate>, now: LocalDateTime): LocalDateTime? =
        all(dates, now.toLocalDate()).map { it.at }.filter { it.isAfter(now) }.minOrNull()

    /** Drops what was shown for days that are over; keys are "id|day|days before|time". Yesterday's can still be late. */
    internal fun prune(shown: Set<String>, today: LocalDate): Set<String> = shown.filterTo(HashSet()) { key ->
        val on = runCatching { LocalDate.parse(key.split('|')[1]) }.getOrNull()
        on != null && !on.isBefore(today.minusDays(1))
    }

    /** Under the title: the day for a date; for a reminder its time, with the day when it is shown late. */
    internal fun firstLine(r: Reminder, today: LocalDate): String = when {
        !r.date.isReminder -> Dates.day(r.on, today)
        r.on == today -> Dates.clock(r.lead.time)
        else -> "${Dates.day(r.on, today)} · ${Dates.clock(r.lead.time)}"
    }

    /** "Mum's birthday · in 7 days". */
    fun headline(title: String, daysLeft: Int): String = when (daysLeft) {
        0 -> "$title · today"
        1 -> "$title · tomorrow"
        else -> "$title · in $daysLeft days"
    }

    /**
     * Shows what is due and sets the alarm for the next reminder. For the dates in [justEdited]
     * nothing is shown: a date added two days ahead shouldn't ring for its week-before reminder.
     */
    @Synchronized
    fun arm(context: Context, justEdited: Set<String> = emptySet()) {
        val app = context.applicationContext as? PactApp ?: return
        val dates = app.dates.dates.value
        val prefs = app.getSharedPreferences("pact_dates", Context.MODE_PRIVATE)
        val now = LocalDateTime.now()
        val shown = prefs.getStringSet(SHOWN, emptySet()).orEmpty()
        val passed = passed(dates, shown, now)
        for (r in toShow(passed.filter { it.date.id !in justEdited })) notify(app, r, now.toLocalDate())
        prefs.edit().putStringSet(SHOWN, prune(shown + passed.map { it.key }, now.toLocalDate())).apply()
        setAlarm(app, next(dates, now))
    }

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 70, Intent(context, DateReminderReceiver::class.java).setAction(ACTION_DUE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun setAlarm(context: Context, at: LocalDateTime?) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = pending(context)
        alarms.cancel(pending)
        if (at == null) return
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runCatching {
            if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending)
            }
        }.onFailure { Log.w(TAG, "no alarm: ${it.message}") }
    }

    private fun notify(context: Context, r: Reminder, today: LocalDate) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Two channels, so the phone's settings can give reminders their own sound.
        val channel = if (r.date.isReminder) CHANNEL_REMINDERS else CHANNEL
        manager.createNotificationChannel(
            NotificationChannel(channel, if (r.date.isReminder) "Reminders" else "Important dates", NotificationManager.IMPORTANCE_HIGH),
        )
        val open = PendingIntent.getActivity(
            context, r.date.id.hashCode(),
            Intent(context, MainActivity::class.java)
                .putExtra(ScreenWidget.EXTRA_OPEN, OPEN_DATE + r.date.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val daysLeft = ChronoUnit.DAYS.between(today, r.on).toInt()
        val text = listOf(firstLine(r, today), r.date.note.trim()).filter { it.isNotEmpty() }.joinToString("\n")
        val notice = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_date)
            .setContentTitle(if (r.date.isReminder) r.date.title else headline(r.date.title, daysLeft))
            .setContentText(text.lineSequence().first())
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(r.date.id.hashCode(), notice) }
            .onFailure { Log.w(TAG, "reminder not shown: ${it.message}") }
    }

    /** The page a reminder opens: "date:<id>". */
    const val OPEN_DATE = "date:"
}

/** The reminder alarm, and the clock or time zone changing under it. */
class DateReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? PactApp ?: return
        val result = goAsync()
        app.scope.launch {
            runCatching { DateReminders.arm(app) }
            result.finish()
        }
    }
}
