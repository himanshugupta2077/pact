package app.pact.ship

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import app.pact.R
import app.pact.hotspot.Hotspot
import app.pact.hotspot.Relay
import app.pact.widget.MacWidget
import app.pact.widget.PactWidget
import app.pact.widget.clockText
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** What the Mac said to "go to sleep". */
sealed interface SleepAnswer {
    data object Ok : SleepAnswer

    /** It said no, or was never reached: it is still awake. */
    data class No(val why: String) : SleepAnswer

    /** The request went out and no answer came back: it may be asleep. */
    data object Unknown : SleepAnswer
}

/** A sleep asked for from here. [wakeAtMs] null: until the lid is opened. */
data class MacNap(val askedAtMs: Long, val wakeAtMs: Long?)

/**
 * Puts the Mac to sleep from the widget and has it wake at a set time. The Mac schedules its
 * own wake; this phone's part is the hotspot, on just before that time so the Mac finds
 * internet. The alarm is set before the Mac is asked, so a lost answer can't leave it offline.
 * The Mac tells Telegram when it is back. Only this phone can tell when it isn't, so it says so.
 */
object MacSleep {
    private const val TAG = "PactMacSleep"
    private const val PREFS = "pact_mac_sleep"
    private const val CHANNEL = "mac_sleep"
    private const val NOTICE_ID = 47
    const val ACTION_DUE = "app.pact.MAC_WAKES"

    /** The hotspot takes up to half a minute to come on. */
    const val LEAD_MS = 45_000L

    /** The Mac's last spare wake is 5 minutes after the time, and going online takes a while. */
    const val WAIT_MS = 9 * 60_000L

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun nap(context: Context): MacNap? {
        val p = prefs(context)
        val asked = p.getLong("asked", 0L)
        if (asked == 0L) return null
        return MacNap(asked, p.getLong("wake", 0L).takeIf { it > 0L })
    }

    /** The nap to show: asked for, and the Mac hasn't been heard from since. */
    fun showing(context: Context, now: Long = System.currentTimeMillis()): MacNap? =
        nap(context)?.takeIf { stillAsleep(it, MacStatus.cached(context), now) }

    /** Shortest and longest sleep with a wake time. The Mac takes a few seconds to fall asleep. */
    const val MIN_SECONDS = 60L
    const val MAX_SECONDS = 7 * 86_400L

    /** The last pick in seconds; null for "until I open it". */
    fun lastSeconds(context: Context): Long? = prefs(context).getLong("seconds", 20 * 60L).takeIf { it > 0L }

    /** The clock time last picked, or null when the last pick was a length or no wake time. */
    fun lastTime(context: Context): LocalTime? =
        prefs(context).getInt("at", -1).takeIf { it in 0 until 24 * 60 }?.let { LocalTime.of(it / 60, it % 60) }

    /**
     * Asks the Mac. Blocking; call off the main thread. [seconds] null: no wake time.
     * With [at], a clock time, the wake is when the clock next shows it and [seconds] only says how far off that is.
     */
    fun ask(context: Context, seconds: Long?, at: LocalTime? = null): Pair<SleepAnswer, MacNap> {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        // Whole seconds: that is what the Mac's scheduler takes.
        val nap = MacNap(now, if (at != null) nextAt(at, now) else seconds?.let { now / 1000 * 1000 + it * 1000L })
        val before = nap(app)
        save(app, nap)
        prefs(app).edit().putInt("at", at?.let { it.hour * 60 + it.minute } ?: -1).apply {
            // A clock time leaves the last length alone.
            if (at == null) putLong("seconds", seconds ?: 0L)
        }.apply()
        val answer = MacRemote.sleep(app, nap.wakeAtMs)
        if (answer is SleepAnswer.No) save(app, before)
        Relay.log(app, "Mac asked to sleep${nap.wakeAtMs?.let { " until ${clock(it)}" } ?: ""}: ${if (answer is SleepAnswer.No) answer.why else answer}")
        redraw(app)
        return answer to nap
    }

    private fun save(context: Context, nap: MacNap?) {
        val edit = prefs(context).edit()
        if (nap == null) edit.remove("asked").remove("wake") else edit.putLong("asked", nap.askedAtMs).putLong("wake", nap.wakeAtMs ?: 0L)
        edit.commit()
        setAlarm(context)
    }

    /** Also after a reboot or an update, which drop alarms. */
    fun setAlarm(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = PendingIntent.getBroadcast(
            context, 60, Intent(context, MacSleepReceiver::class.java).setAction(ACTION_DUE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        alarms.cancel(pending)
        val wake = nap(context)?.wakeAtMs ?: return
        if (System.currentTimeMillis() > wake + WAIT_MS) return
        runCatching {
            if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wake - LEAD_MS, pending)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, wake - LEAD_MS, pending)
            }
        }.onFailure { Log.w(TAG, "no alarm: ${it.message}") }
    }

    /**
     * Just before the Mac wakes: hotspot on, then waits for the Mac to answer. The hotspot is
     * tried three times at most, because the Quick Settings way wakes the screen.
     * [started] runs after the first try.
     */
    fun bringBack(context: Context, started: () -> Unit) {
        val app = context.applicationContext
        val wake = nap(app)?.wakeAtMs
        if (wake == null) return started()
        val lock = app.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pact:mac-wakes")
        lock?.acquire(LEAD_MS + WAIT_MS + 60_000L)
        try {
            // A short sleep's alarm comes before the Mac is even asleep: its answer means nothing then.
            if (wake - (nap(app)?.askedAtMs ?: 0L) > 3 * 60_000L && MacRemote.refreshNow(app)) {
                Relay.log(app, "Mac is awake already: the hotspot stays as it is")
                return finish(app)
            }
            val tries = ArrayDeque(listOf(0L, wake + 60_000L, wake + 3 * 60_000L))
            var last = ""
            while (System.currentTimeMillis() < wake + WAIT_MS) {
                if (nap(app)?.wakeAtMs != wake) return
                if (tries.isNotEmpty() && System.currentTimeMillis() >= tries.first()) {
                    tries.removeFirst()
                    last = runCatching { Hotspot.set(app, true) }.getOrElse { "failed: ${it.message}" }
                    Relay.log(app, "hotspot on for the Mac waking at ${clock(wake)}: $last")
                    started()
                }
                Thread.sleep(10_000)
                if (System.currentTimeMillis() >= wake && MacRemote.refreshNow(app)) {
                    Relay.log(app, "Mac is back")
                    return finish(app)
                }
            }
            Relay.log(app, "no answer from the Mac ${WAIT_MS / 60_000} min after it was due; hotspot: $last")
            tellMissing(app, wake)
            finish(app)
        } finally {
            started()
            runCatching { lock?.release() }
        }
    }

    private fun finish(context: Context) {
        save(context, null)
        redraw(context)
    }

    private fun redraw(context: Context) {
        PactWidget.updateAll(context)
        MacWidget.updateAll(context)
    }

    private fun tellMissing(context: Context, wake: Long) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Mac sleep", NotificationManager.IMPORTANCE_HIGH))
        manager.notify(
            NOTICE_ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.widget_ic_moon)
                .setContentTitle("The Mac hasn't come back")
                .setContentText("It was due at ${clock(wake)}. Check the hotspot, or open the lid.")
                .setAutoCancel(true)
                .build(),
        )
    }

    fun clock(ms: Long): String = clockText(ms, System.currentTimeMillis(), ZoneId.systemDefault())
}

/**
 * True until the Mac is heard from again. Its goodbye, sent as it falls asleep, comes within
 * a minute of asking and doesn't count. A wake time long past means the wait is over too.
 */
fun stillAsleep(nap: MacNap, report: MacReport?, nowMs: Long): Boolean {
    if (nap.wakeAtMs != null && nowMs > nap.wakeAtMs + MacSleep.WAIT_MS) return false
    val heard = report?.publishedAtMs ?: return true
    return report.sleeping || heard < nap.askedAtMs + 60_000L
}

/** "Back at 8:52 pm", or how it wakes without a time. */
fun napText(nap: MacNap, clock: (Long) -> String): String =
    nap.wakeAtMs?.let { "Back at ${clock(it)}" } ?: "Until you open the lid"

/** The alarm just before the Mac wakes. */
class MacSleepReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MacSleep.ACTION_DUE) return
        // Held until the hotspot has been asked for; the wake lock covers the rest.
        val pending = goAsync()
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val app = context.applicationContext
        Thread({
            runCatching { MacSleep.bringBack(app) { if (done.compareAndSet(false, true)) pending.finish() } }
                .onFailure { Relay.log(app, "waiting for the Mac failed: ${it.message}") }
        }, "mac-wakes").start()
    }
}

/** The custom time's units, largest first. */
enum class NapUnit(val label: String, val seconds: Long) {
    DAYS("days", 86_400L), HOURS("hours", 3_600L), MINUTES("min", 60L), SECONDS("sec", 1L);

    companion object {
        /** The largest unit that [seconds] is a whole number of, so 5400 shows as 90 min. */
        fun of(seconds: Long): NapUnit = entries.first { seconds % it.seconds == 0L }
    }
}

/** Seconds from what was typed ("1.5", hours), or null when it isn't a number above zero. */
fun customSeconds(typed: String, unit: NapUnit): Long? {
    val n = typed.trim().replace(',', '.').toDoubleOrNull() ?: return null
    if (n.isNaN() || n <= 0.0 || n > 1e7) return null
    return Math.round(n * unit.seconds)
}

/** When the clock next shows [at]: later today, else tomorrow. */
fun nextAt(at: LocalTime, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val ms = today.atTime(at).atZone(zone).toInstant().toEpochMilli()
    return if (ms > nowMs) ms else today.plusDays(1).atTime(at).atZone(zone).toInstant().toEpochMilli()
}

/** Why [seconds] can't be a wake time, or null when it can. */
fun napProblem(seconds: Long?): String? = when {
    seconds == null -> "Type a number."
    seconds < MacSleep.MIN_SECONDS -> "A minute at least: the Mac needs a moment to fall asleep."
    seconds > MacSleep.MAX_SECONDS -> "A week at most."
    else -> null
}

/** "1 h 30 min", "45 s", "2 days 3 h": the two largest parts. */
fun napLength(seconds: Long): String {
    val parts = listOf(seconds / 86_400 to "day", seconds % 86_400 / 3600 to "h", seconds % 3600 / 60 to "min", seconds % 60 to "s")
        .filter { it.first > 0 }.take(2)
    return parts.joinToString(" ") { (n, u) -> if (u == "day") "$n day${if (n == 1L) "" else "s"}" else "$n $u" }
}
