package app.pact.timers

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import app.pact.MainActivity
import app.pact.PactApp
import app.pact.enforce.PactAccessibilityService
import app.pact.modules.Module
import app.pact.ship.AllDevices
import app.pact.ship.MacRemote
import app.pact.ship.PhoneShip
import app.pact.util.shiftDays
import app.pact.util.startOfDayMs
import app.pact.widget.ScreenWidget
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/**
 * The daily timers' notification, there as long as the module is on: a live update, so Android
 * shows the running timer as a chip in the status bar and as a card on top of the open shade.
 *
 * What runs and how much was used both come from Android's usage events, the clock Pact's
 * uploads use, so the two can't disagree and it goes on in payment mode, when the accessibility
 * service is off. That service only says when to look again. With the screen off or locked the
 * card stands still, paused, and nothing here wakes the phone.
 */
object DayTimers {
    const val OPEN = "daily-timers"
    const val ACTION_GONE = "app.pact.TIMERS_GONE"
    private const val TAG = "PactTimers"
    private const val CHANNEL = "daily_timers"
    private const val NOTICE_ID = 4720
    private const val PREFS = "pact_day_timers"
    private const val KEY_MAC = "mac"
    private const val KEY_LATEST = "latest"
    /** How often the Mac is asked while the phone is in use. Its time hardly moves then. */
    private const val MAC_EVERY_MS = 5 * 60_000L
    private const val MAC_RETRY_MS = 60_000L
    /** Longest wait between looks: the other devices' time may have changed. */
    private const val LOOK_EVERY_MS = 30_000L
    /** Without the accessibility service nothing says that the app in front changed. */
    private const val LOOK_ALONE_MS = 5_000L
    /** Usage events come a moment after the window. */
    private const val SETTLE_MS = 600L

    private val _lines = MutableStateFlow<List<TimerLine>>(timerLines(emptyMap(), null, null))
    /** The three timers as last worked out, for the module's page. */
    val lines: StateFlow<List<TimerLine>> = _lines

    private val look = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var frontPackage: String? = null
    @Volatile private var macDue = 0L
    private val asking = AtomicBoolean(false)
    /** What the notification says now, and when its clock runs out. Null: post it again. */
    @Volatile private var posted: TimerCard? = null
    private var postedEnd = 0L

    /** From the accessibility service, on every pass. */
    fun front(packageName: String?) {
        if (packageName == null || packageName == frontPackage) return
        frontPackage = packageName
        look.trySend(Unit)
    }

    /**
     * The notification was swiped away: put it back at once. Android refuses the swipe itself once
     * Pact has the exemption given over adb (README); this is for a phone without it.
     */
    fun gone() {
        posted = null
        look.trySend(Unit)
    }

    fun chipAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < 36 ||
        context.getSystemService(NotificationManager::class.java)?.canPostPromotedNotifications() != false

    suspend fun watch(app: PactApp) {
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                look.trySend(Unit)
            }
        }
        app.registerReceiver(
            screen,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
        )
        app.scope.launch { app.modules.state.collect { look.trySend(Unit) } }
        var wasInUse = false
        while (coroutineContext.isActive) {
            val on = app.modules.isOn(Module.DAILY_TIMERS)
            val power = app.getSystemService(PowerManager::class.java)
            val lit = power?.isInteractive == true
            val inUse = lit && app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
            var wait: Long? = null
            if (!on) {
                // Also one left from before Pact restarted.
                clear(app)
            } else {
                if (inUse && !wasInUse) macDue = 0L
                if (inUse) askMac(app)
                wait = runCatching { update(app, inUse) }
                    .onFailure { Log.w(TAG, "not updated: ${it.message}") }
                    .getOrDefault(LOOK_EVERY_MS)
                // Off: until something happens. On but locked: the unlock may come late in the broadcast queue.
                if (!lit) wait = null else if (!inUse) wait = LOOK_ALONE_MS
            }
            wasInUse = inUse
            val called = if (wait == null) look.receive().let { true } else withTimeoutOrNull(wait) { look.receive() } != null
            if (called && power?.isInteractive == true) delay(SETTLE_MS)
        }
    }

    /** Works the timers out, shows them, and says how long that stays true. */
    private fun update(app: PactApp, inUse: Boolean): Long {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val phone = AllDevices.phoneNow(app) ?: return LOOK_EVERY_MS
        val server = AllDevices.cached(app)
        val mac = prefs.getString(KEY_MAC, null)?.let { runCatching { MacTimers.parse(it) }.getOrNull() }
        val today = LocalDate.now(ZoneId.systemDefault()).toString()
        val used = timerSeconds(today, phone.perCategory, PhoneShip(app).deviceId(), server, mac)
        val running = phone.front?.takeIf { inUse }?.let { category ->
            val bucket = server?.categoryBuckets?.get(category) ?: "personal"
            DayTimer.of(bucket, server?.buckets?.firstOrNull { it.id == bucket }?.classId)
        }
        if (running != null && prefs.getString(KEY_LATEST, null) != running.id) {
            prefs.edit().putString(KEY_LATEST, running.id).apply()
        }
        val latest = DayTimer.entries.firstOrNull { it.id == prefs.getString(KEY_LATEST, null) } ?: DayTimer.WORK
        val now = timerLines(used, mac, running)
        _lines.value = now
        show(app, timerCard(now, latest), phone.atMs)

        val toMidnight = shiftDays(startOfDayMs(phone.atMs), 1) - phone.atMs + 1_000L
        val looks = if (PactAccessibilityService.instance == null) LOOK_ALONE_MS else LOOK_EVERY_MS
        return minOf(looks, toMidnight, now.firstOrNull { it.running }?.let(::msToNextMinute) ?: LOOK_EVERY_MS)
    }

    /** Asks the Mac in the background and looks again when it answers. */
    private fun askMac(app: PactApp) {
        if (SystemClock.elapsedRealtime() < macDue || !asking.compareAndSet(false, true)) return
        app.scope.launch {
            var next = MAC_RETRY_MS
            try {
                val text = MacRemote.timers(app)
                if (text != null && runCatching { MacTimers.parse(text) }.isSuccess) {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MAC, text).apply()
                    next = MAC_EVERY_MS
                    look.trySend(Unit)
                }
            } finally {
                macDue = SystemClock.elapsedRealtime() + next
                asking.set(false)
            }
        }
    }

    private fun clear(context: Context) {
        posted = null
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
    }

    private fun show(context: Context, card: TimerCard, atMs: Long) {
        // The system ticks the seconds. A clock within a second or so is left alone, so it doesn't stutter.
        val drifted = card.countdownMs?.let { abs(atMs + it - postedEnd) > 1_500L } ?: false
        if (!drifted && card.copy(countdownMs = null) == posted?.copy(countdownMs = null) &&
            (card.countdownMs == null) == (posted?.countdownMs == null)
        ) {
            return
        }
        val end = if (card.countdownMs == null) 0L else if (drifted || posted?.countdownMs == null) atMs + card.countdownMs else postedEnd
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            // Default importance keeps it out of the collapsed Silent section. It never makes a sound.
            NotificationChannel(CHANNEL, "Daily timers", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            },
        )
        runCatching { manager.notify(NOTICE_ID, notification(context, card, end)) }
            .onSuccess {
                posted = card
                postedEnd = end
            }
            .onFailure { Log.w(TAG, "not shown: ${it.message}") }
    }

    private fun notification(context: Context, card: TimerCard, endMs: Long): Notification {
        val open = PendingIntent.getActivity(
            context, NOTICE_ID,
            Intent(context, MainActivity::class.java)
                .putExtra(ScreenWidget.EXTRA_OPEN, OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val gone = PendingIntent.getBroadcast(
            context, NOTICE_ID, Intent(context, DayTimersReceiver::class.java).setAction(ACTION_GONE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val color = stageColor(card.stage, night)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(Icon.createWithBitmap(badge(card.badge, card.running)))
            .setContentTitle(card.title)
            .setContentText(card.text)
            .setColor(color)
            .setCategory(Notification.CATEGORY_STOPWATCH)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setDeleteIntent(gone)
            // On its own, or Android folds it in with Pact's other notifications.
            .setGroup("app.pact.timers")
            // Asks Android 16 for the chip and the place on top (Builder.setRequestPromotedOngoing came later).
            .addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
        if (card.countdownMs != null) {
            builder.setWhen(endMs).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
        } else {
            builder.setShowWhen(false)
        }
        if (Build.VERSION.SDK_INT >= 36) {
            if (card.countdownMs == null) builder.setShortCriticalText(card.chip)
            builder.setStyle(
                Notification.ProgressStyle()
                    .addProgressSegment(Notification.ProgressStyle.Segment(card.limitMinutes).setColor(color))
                    .setProgress(card.usedMinutes),
            )
        } else {
            builder.setProgress(card.limitMinutes, card.usedMinutes, false)
        }
        return builder.build()
    }

    /** The Mac's colours: bright on dark, deeper on light. */
    fun stageColor(stage: TimerStage, night: Boolean): Int = when (stage) {
        TimerStage.GREEN -> if (night) 0xFF4DDB6B else 0xFF148033
        TimerStage.YELLOW -> if (night) 0xFFFFD633 else 0xFF9E7000
        TimerStage.ORANGE -> if (night) 0xFFFF9429 else 0xFFC75700
        TimerStage.RED -> if (night) 0xFFFF574D else 0xFFD11F1A
    }.toInt()

    /** The Mac's badge as a status bar icon: filled while it runs, an outline while it is paused. */
    private fun badge(label: String, filled: Boolean): Bitmap {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1 }
        if (!filled) {
            box.style = Paint.Style.STROKE
            box.strokeWidth = 7f
        }
        canvas.drawRoundRect(4f, 12f, size - 4f, size - 12f, 20f, 20f, box)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = -1
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = 66f
            while (measureText(label) > size - 20f && textSize > 20f) textSize -= 2f
            // The letters are cut out, so they read on any bar.
            if (filled) xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        canvas.drawText(label, size / 2f, size / 2f - (text.ascent() + text.descent()) / 2, text)
        return bitmap
    }
}

/** The notification was swiped away. */
class DayTimersReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DayTimers.ACTION_GONE) DayTimers.gone()
    }
}
