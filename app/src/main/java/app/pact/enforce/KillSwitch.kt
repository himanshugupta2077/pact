package app.pact.enforce

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import app.pact.PactApp
import app.pact.calls.CallWatch
import app.pact.modules.Module
import app.pact.util.startOfWeekMs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.File
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.coroutines.coroutineContext

/**
 * The switch for when a payment app still complains: switches off everything they object
 * to (every accessibility service, Pact's own too, Developer options, USB and wireless
 * debugging, the Tailscale VPN) for 5, 20 or 60 minutes, then puts it all back by itself.
 *
 * With Pact's accessibility service off nothing is blocked, so it is kept from becoming a
 * way around the limits: it ends at once when an app Pact would block comes to the front,
 * or when Settings opens while the limits are locked. The time is measured on the boot
 * clock, so a changed clock or a reboot can't stretch it. Every use is logged.
 *
 * The earlier state is saved first, so a crash or reboot can't lose it. If payment mode
 * was running, its saved state is taken over, since that is the real "before".
 */
object KillSwitch {
    private const val TAG = "PactKill"
    private const val ADB_WIFI = "adb_wifi_enabled"
    private const val TAILSCALE = "com.tailscale.ipn"
    private const val CHANNEL = "payment_switch"
    const val NOTICE_ID = 4712
    const val ACTION_DUE = "app.pact.KILL_DUE"
    const val ACTION_BACK_ON = "app.pact.KILL_BACK_ON"

    /** Minutes offered on the home screen. */
    val CHOICES = listOf(5, 20, 60)

    /** Opening these with the limits locked ends the switch: Pact's own pages there are only guarded while accessibility is on. */
    private val SETTINGS_APPS = setOf(
        "com.android.settings",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    private fun prefs(context: Context) = context.getSharedPreferences("pact_kill", Context.MODE_PRIVATE)

    fun isOn(context: Context): Boolean = prefs(context).getLong("since", 0L) > 0L

    fun since(context: Context): Long = prefs(context).getLong("since", 0L)

    /** Time left before everything comes back on, or 0 when it is due (or off). */
    fun remainingMs(context: Context): Long {
        val p = prefs(context)
        if (p.getLong("since", 0L) == 0L) return 0L
        return remaining(p.getLong("until_elapsed", 0L), p.getInt("boot", -1), SystemClock.elapsedRealtime(), bootCount(context))
    }

    /** A reboot ends it: the boot clock started over, so the saved end means nothing. */
    fun remaining(untilElapsed: Long, savedBoot: Int, nowElapsed: Long, boot: Int): Long =
        if (savedBoot != boot) 0L else (untilElapsed - nowElapsed).coerceIn(0L, CHOICES.max() * 60_000L)

    @Synchronized
    fun engage(context: Context, minutes: Int): Boolean {
        if (!SecureSettings.canWrite(context) || isOn(context)) return false
        val asked = minutes.coerceIn(1, CHOICES.max())
        val resolver = context.contentResolver
        val before = BankMode.abandon(context) ?: BankMode.Snapshot.read(context)
        val vpn = vpnOn(context)
        val until = SystemClock.elapsedRealtime() + asked * 60_000L
        val saved = prefs(context).edit()
            .putLong("since", System.currentTimeMillis())
            .putLong("until_elapsed", until)
            .putInt("boot", bootCount(context))
            .putInt("minutes", asked)
            .putString("a11y_services", before.a11yServices)
            .putInt("a11y_enabled", before.a11yEnabled)
            .putInt("dev", before.dev)
            .putInt("adb", before.adb)
            .putInt("adb_wifi", before.adbWifi)
            .putBoolean("vpn", vpn)
            .commit()
        if (!saved) return false
        val keepAdb = BankMode.keepAdb(context)
        if (!keepAdb) CallWatch.saveBeforeHelperEnds(context)
        runCatching {
            if (!keepAdb) {
                Settings.Global.putInt(resolver, ADB_WIFI, 0)
                Settings.Global.putInt(resolver, Settings.Global.ADB_ENABLED, 0)
                Settings.Global.putInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
            }
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        }.onFailure { Log.w(TAG, "could not switch everything off: ${it.message}") }
        if (vpn) tailscale(context, connect = false)
        scheduleDue(context, until)
        startService(context, asked * 60_000L)
        KillLog.add(context, "on", asked, "")
        Log.i(TAG, "on for $asked min")
        return true
    }

    @Synchronized
    fun release(context: Context, reason: String) {
        val p = prefs(context)
        val since = p.getLong("since", 0L)
        if (since == 0L) return
        val resolver = context.contentResolver
        runCatching {
            if (p.getInt("dev", 0) == 1) Settings.Global.putInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
            if (p.getInt("adb", 0) == 1) Settings.Global.putInt(resolver, Settings.Global.ADB_ENABLED, 1)
            // Switching wireless debugging on restarts adb, so only when it really changed.
            if (p.getInt("adb_wifi", 0) == 1 && Settings.Global.getInt(resolver, ADB_WIFI, 0) == 0) {
                Settings.Global.putInt(resolver, ADB_WIFI, 1)
            }
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, p.getString("a11y_services", "").orEmpty())
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, p.getInt("a11y_enabled", 0))
        }.onFailure { Log.w(TAG, "could not restore: ${it.message}") }
        val vpn = p.getBoolean("vpn", false)
        val asked = p.getInt("minutes", 0)
        p.edit().clear().commit()
        SecureSettings.ensureAccessibility(context)
        if (vpn) tailscale(context, connect = true)
        context.getSystemService(AlarmManager::class.java)?.cancel(duePending(context))
        context.stopService(Intent(context, KillSwitchService::class.java))
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
        // A reboot in between leaves no honest measure of the time used, so count what was asked for.
        val used = ((System.currentTimeMillis() - since + 59_999L) / 60_000L).toInt().coerceIn(0, asked)
        KillLog.add(context, "off", used, reason)
        (context.applicationContext as? PactApp)?.kickHelper("payment switch off")
        Log.i(TAG, "off after $used min: $reason")
    }

    /** Called at start, by the alarm and by the 15 s loop, in case the watcher isn't running. */
    fun releaseIfDue(context: Context): Boolean {
        if (!isOn(context) || remainingMs(context) > 0L) return false
        release(context, "time up")
        return true
    }

    /** Runs for the life of the process. Ends the switch on time, or early when it is being misused. */
    suspend fun watch(app: PactApp) {
        var queriedTo = 0L
        while (coroutineContext.isActive) {
            delay(1_000)
            if (!isOn(app)) {
                queriedTo = 0L
                continue
            }
            if (releaseIfDue(app)) continue
            val now = System.currentTimeMillis()
            if (queriedTo == 0L) queriedTo = since(app)
            val front = BankMode.latestResumed(app, queriedTo, now)
            queriedTo = now
            if (front == null) continue
            val guarded = app.modules.isOn(Module.PROTECTION) && !app.lock.isUnlocked()
            when {
                app.engine.shouldBlock(front) -> release(app, "blocked app $front")
                guarded && front in SETTINGS_APPS -> release(app, "opened $front")
            }
        }
    }

    private fun bootCount(context: Context): Int =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun duePending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 1, Intent(context, KillSwitchReceiver::class.java).setAction(ACTION_DUE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Wakes Pact to put everything back even if its process was killed in the meantime. */
    private fun scheduleDue(context: Context, untilElapsed: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        runCatching {
            if (exact) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, untilElapsed, duePending(context))
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, untilElapsed, duePending(context))
            }
        }.onFailure { Log.w(TAG, "no alarm: ${it.message}") }
    }

    /** Counts down to the end and offers "Turn back on now". */
    fun notification(context: Context, leftMs: Long): Notification {
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Off for a payment", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            },
        )
        val backOn = PendingIntent.getBroadcast(
            context, 2, Intent(context, KillSwitchReceiver::class.java).setAction(ACTION_BACK_ON),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Pact is off for a payment")
            .setContentText("Everything comes back on when this runs out")
            .setWhen(System.currentTimeMillis() + leftMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Turn back on now", backOn).build())
            .build()
    }

    /**
     * With its accessibility service off, nothing else keeps Pact's process alive, and the
     * watcher that ends the switch early lives in it. A foreground service does.
     */
    private fun startService(context: Context, leftMs: Long) {
        runCatching { context.startForegroundService(Intent(context, KillSwitchService::class.java)) }
            .onFailure {
                Log.w(TAG, "no foreground service: ${it.message}")
                runCatching {
                    context.getSystemService(NotificationManager::class.java)?.notify(NOTICE_ID, notification(context, leftMs))
                }
            }
    }

    private fun vpnOn(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    }

    /** Tailscale takes connect/disconnect broadcasts from any app. */
    private fun tailscale(context: Context, connect: Boolean) {
        val action = if (connect) "com.tailscale.ipn.CONNECT_VPN" else "com.tailscale.ipn.DISCONNECT_VPN"
        runCatching {
            context.sendBroadcast(Intent(action).setComponent(ComponentName(TAILSCALE, "$TAILSCALE.IPNReceiver")))
        }
    }
}

/** Holds the countdown notification, and with it Pact's process, while the switch is on. */
class KillSwitchService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val left = KillSwitch.remainingMs(this)
        val started = left > 0L && runCatching {
            val notification = KillSwitch.notification(this, left)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(KillSwitch.NOTICE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(KillSwitch.NOTICE_ID, notification)
            }
        }.isSuccess
        if (!started) stopSelf()
        return START_STICKY
    }
}

/** The alarm at the end of the time, and the notification's "Turn back on now". */
class KillSwitchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            KillSwitch.ACTION_DUE -> KillSwitch.releaseIfDue(context)
            KillSwitch.ACTION_BACK_ON -> KillSwitch.release(context, "turned back on")
        }
    }
}

/**
 * `files/kill-log.csv`: when, on or off, minutes (asked for on "on", used on "off"), and why
 * it ended. The warning before switching off shows this week's count from it.
 */
object KillLog {
    private const val MAX_BYTES = 128_000L

    private fun file(context: Context) = File(context.filesDir, "kill-log.csv")

    @Synchronized
    fun add(context: Context, what: String, minutes: Int, reason: String) {
        runCatching {
            val file = file(context)
            if (file.length() > MAX_BYTES) file.writeText(file.readLines().takeLast(500).joinToString("\n", postfix = "\n"))
            val stamp = OffsetDateTime.now(ZoneId.systemDefault()).withNano(0)
            file.appendText("$stamp,$what,$minutes,${reason.replace(',', ' ')}\n")
        }
    }

    /** Times switched off since Monday, and the minutes it stayed off. */
    fun thisWeek(context: Context): Pair<Int, Int> {
        val lines = runCatching { file(context).readLines() }.getOrDefault(emptyList())
        return week(lines, startOfWeekMs())
    }

    fun week(lines: List<String>, weekStartMs: Long): Pair<Int, Int> {
        var times = 0
        var minutes = 0
        for (line in lines) {
            val parts = line.split(',')
            if (parts.size < 3) continue
            val at = runCatching { OffsetDateTime.parse(parts[0]).toInstant().toEpochMilli() }.getOrNull() ?: continue
            if (at < weekStartMs) continue
            when (parts[1]) {
                "on" -> times++
                "off" -> minutes += parts[2].toIntOrNull() ?: 0
            }
        }
        return times to minutes
    }
}
