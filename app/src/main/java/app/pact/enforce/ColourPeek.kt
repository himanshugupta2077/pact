package app.pact.enforce

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.TileService
import java.io.File
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.math.max

/**
 * Colour for a few minutes instead of switching black and white off. It goes back to grey
 * by itself; the notification counts down and offers +5, +10 and Grey now.
 * Every start, extension and early end is logged, to see which apps make colour worth it.
 */
object ColourPeek {
    const val MINUTES = 5
    private const val PREFS = "pact_colour_peek"
    private const val KEY_UNTIL = "until"
    private const val CHANNEL = "colour_peek"
    private const val NOTICE_ID = 4711
    const val ACTION = "app.pact.COLOUR_PEEK"
    const val EXTRA_MINUTES = "minutes"

    @Volatile
    private var until = -1L

    private fun load(context: Context): Long {
        if (until < 0) until = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_UNTIL, 0L)
        return until
    }

    private fun save(context: Context, value: Long) {
        until = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_UNTIL, value).apply()
    }

    /** End of the peek in wall-clock ms, or 0. */
    fun until(context: Context): Long = load(context).takeIf { it > System.currentTimeMillis() } ?: 0L

    /** Called by the accessibility service on every tick. Clears an expired peek once. */
    fun isActive(context: Context): Boolean {
        val end = load(context)
        if (end == 0L) return false
        if (end > System.currentTimeMillis()) return true
        save(context, 0L)
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
        refreshTile(context)
        return false
    }

    /** Starts a peek, or adds [minutes] to the one running. */
    fun add(context: Context, minutes: Int) {
        val now = System.currentTimeMillis()
        val running = load(context) > now
        val next = max(now, load(context)) + minutes * 60_000L
        save(context, next)
        ColourLog.add(context, if (running) "extend" else "peek", minutes)
        notice(context, next)
        refreshTile(context)
    }

    fun greyNow(context: Context) {
        if (load(context) <= System.currentTimeMillis()) return
        val leftMin = ((load(context) - System.currentTimeMillis()) / 60_000L).toInt()
        save(context, 0L)
        ColourLog.add(context, "grey-now", leftMin)
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
        refreshTile(context)
    }

    private fun refreshTile(context: Context) {
        runCatching { TileService.requestListeningState(context, ComponentName(context, ColourTile::class.java)) }
    }

    private fun notice(context: Context, end: Long) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.deleteNotificationChannel("colour")
        // Default importance keeps it out of the collapsed Silent section, so the buttons show.
        // It never makes a sound.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Colour for a few minutes", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            },
        )
        fun action(label: String, minutes: Int, code: Int): Notification.Action {
            val intent = Intent(context, ColourPeekReceiver::class.java).setAction(ACTION).putExtra(EXTRA_MINUTES, minutes)
            val pending = PendingIntent.getBroadcast(
                context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return Notification.Action.Builder(null, label, pending).build()
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(app.pact.R.drawable.ic_colour)
            .setContentTitle("Colour is on")
            .setContentText("Back to black and white when this runs out")
            .setWhen(end)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setTimeoutAfter(end - System.currentTimeMillis() + 2_000L)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setGroup("app.pact.colour")
            .addAction(action("+5 min", 5, 1))
            .addAction(action("+10 min", 10, 2))
            .addAction(action("Grey now", 0, 3))
            .build()
        runCatching { manager.notify(NOTICE_ID, notification) }
    }
}

/** The notification's +5, +10 and Grey now buttons. */
class ColourPeekReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ColourPeek.ACTION) return
        val minutes = intent.getIntExtra(ColourPeek.EXTRA_MINUTES, 0)
        if (minutes > 0) ColourPeek.add(context, minutes) else ColourPeek.greyNow(context)
    }
}

/**
 * `files/colour-log.csv`: when, what (peek, extend, grey-now, module-off, module-on),
 * minutes, and the app in front. Kept on the phone; read it over USB.
 */
object ColourLog {
    private const val MAX_BYTES = 256_000L

    @Volatile
    var frontPackage: String? = null

    fun add(context: Context, what: String, minutes: Int) {
        runCatching {
            val file = File(context.filesDir, "colour-log.csv")
            if (file.length() > MAX_BYTES) file.writeText(file.readLines().takeLast(500).joinToString("\n", postfix = "\n"))
            val stamp = OffsetDateTime.now(ZoneId.systemDefault()).withNano(0)
            file.appendText("$stamp,$what,$minutes,${frontPackage.orEmpty()}\n")
        }
    }

    /** Peeks started today and the minutes they asked for, extensions included. */
    fun today(context: Context): Pair<Int, Int> {
        val file = File(context.filesDir, "colour-log.csv")
        if (!file.isFile) return 0 to 0
        val day = OffsetDateTime.now(ZoneId.systemDefault()).toLocalDate().toString()
        var peeks = 0
        var minutes = 0
        file.forEachLine { line ->
            val parts = line.split(',')
            if (parts.size < 3 || !parts[0].startsWith(day)) return@forEachLine
            if (parts[1] == "peek") peeks++
            if (parts[1] == "peek" || parts[1] == "extend") minutes += parts[2].toIntOrNull() ?: 0
        }
        return peeks to minutes
    }
}
