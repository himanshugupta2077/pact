package app.pact.calls

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import app.pact.PactApp
import app.pact.R
import app.pact.helper.Helper
import app.pact.modules.Module
import app.pact.util.ModuleLog
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.LocalDateTime
import java.util.concurrent.Executor
import kotlin.concurrent.thread

/**
 * Records every call by itself: a phone call, or any app that puts the phone in call mode
 * (Teams, Slack, WhatsApp...). The helper does the recording and ends it with the call; this
 * starts it, shows it, and says so when a call is not being recorded.
 */
object CallWatch {
    const val MODULE = "calls"
    private const val CHANNEL_ON = "call_recording"
    private const val CHANNEL_ALERT = "call_recording_alert"
    private const val NOTICE_ID = 4731
    private const val CHANNEL_ASK = "call_recording_who"
    private const val ALERT_ID = 4732
    private const val ASK_ID = 4733

    private val kick = Channel<Unit>(Channel.CONFLATED)

    /** What the helper last said it was doing. */
    @Volatile var recording = false
        private set

    /** When the call being recorded started, which names its file and its details. */
    @Volatile private var current: String? = null

    /** Stop or Discard was tapped: leave the rest of this call alone. */
    @Volatile private var skipCall = false

    fun folder(context: Context): File = File(context.getExternalFilesDir(null), "calls")

    suspend fun watch(app: PactApp) {
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        if (Build.VERSION.SDK_INT < 31) return
        audio.addOnModeChangedListener(Executor { it.run() }) { kick.trySend(Unit) }
        // A helper that kept recording while Pact restarted.
        recording = Helper.request(app, "rec status", 3_000)?.startsWith("recording ") == true
        var warned = false
        while (true) {
            val inCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
            runCatching {
                when {
                    recording -> follow(app)
                    !inCall -> {
                        skipCall = false
                        warned = false
                    }
                    !app.modules.isOn(Module.CALLS) || skipCall -> Unit
                    else -> {
                        val problem = start(app)
                        if (problem == null) {
                            app.getSystemService(NotificationManager::class.java)?.cancel(ALERT_ID)
                        } else if (!warned) {
                            warned = true
                            ModuleLog.log(app, MODULE, "not recording: $problem")
                            alert(app, "This call isn't being recorded", problem)
                        }
                    }
                }
            }
            withTimeoutOrNull(if (recording || inCall) 2_000L else 60_000L) { kick.receive() }
        }
    }

    /** Null when it started, else why not. */
    private fun start(app: PactApp): String? {
        val stamp = CallBook.stamp(LocalDateTime.now())
        val folder = folder(app).apply { mkdirs() }
        val command = "rec start ${File(folder, stamp).path}"
        val reply = Helper.request(app, command) ?: run {
            val state = Helper.ensureRunning(app, "a call started")
            if (state != "started" && state != "running") return "Helper is off: $state"
            Helper.request(app, command) ?: return "Helper did not answer"
        }
        if (reply != "recording" && reply != "already recording") return reply
        recording = true
        current = stamp
        // Already there, so a recording that is cut off still knows its call.
        CallBook.update(app, stamp) { it }
        ModuleLog.log(app, MODULE, "started")
        show(app, "Recording this call", "")
        return null
    }

    private suspend fun follow(app: PactApp) {
        val reply = Helper.request(app, "rec status", 3_000)
        if (reply != null && reply.startsWith("recording ")) {
            val parts = reply.split(" ", limit = 5)
            val seconds = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            current?.let { stamp -> learn(app, stamp, parts.getOrNull(4).orEmpty()) }
            show(app, "Recording ${parts.getOrNull(4).orEmpty().ifEmpty { "this call" }}", "%d:%02d".format(seconds / 60, seconds % 60))
            return
        }
        // Between the last frame and the saved file the helper is briefly busy.
        if (reply == null) delay(500)
        recording = false
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
        val result = reply ?: "the helper stopped during the call; what it had is finished with the next one"
        ModuleLog.log(app, MODULE, result.replace(folder(app).path + "/", ""))
        // Stretches where your side is missing, and whether Android did it.
        val mic = if (reply == null) null else Helper.request(app, "rec mic", 3_000)
        val missing = mic?.takeIf { it != "ok" && it != "unknown" }.orEmpty()
        if (missing.isNotEmpty()) ModuleLog.log(app, MODULE, "your mic, seconds: $missing")
        val stamp = current
        current = null
        if (stamp != null) {
            CallBook.update(app, stamp) { it.copy(mic = missing) }
            // An unanswered call is not worth a question.
            CallSender.afterCall(app, stamp, ask = reply?.startsWith("saved") == true)
        }
        when {
            reply == null || reply.startsWith("failed") -> alert(app, "Call recording was cut off", result)
            reply.startsWith("far side silent") -> alert(app, "Only your side was recorded", "The other side of the last call was silent.")
        }
    }

    /** Notes the app and, from the call's own notification, who it is with. */
    private fun learn(app: PactApp, stamp: String, label: String) {
        if (label.isEmpty()) return
        val known = CallBook.get(app, stamp)
        if (known.app == label && known.who.isNotEmpty()) return
        // Phone calls are looked up in the call log afterwards, which also has the number.
        val who = known.who.ifEmpty { if (label == "Phone") "" else Caller.fromNotification(app, label).orEmpty() }
        if (known.app != label || who != known.who) CallBook.update(app, stamp) { it.copy(app = label, who = who) }
    }

    /** Asked once a person: which folder their calls go in on the Mac. */
    fun ask(context: Context, call: CallBook.Call) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ASK, "Who a call was with", NotificationManager.IMPORTANCE_LOW),
        )
        val note = Notification.Builder(context, CHANNEL_ASK)
            .setSmallIcon(R.drawable.ic_call_record)
            .setContentTitle("Who is ${call.who}?")
            .setContentText("Their calls go in this folder on your Mac.")
            .setAutoCancel(true)
        for (category in listOf(CallCategory.FAMILY, CallCategory.FRIENDS, CallCategory.WORK)) {
            // The data makes each button's intent its own.
            val intent = Intent(context, CallReceiver::class.java).setAction(ACTION_CATEGORY)
                .setData(Uri.parse("pact-call:${call.stamp}/${category.name}"))
            val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            note.addAction(Notification.Action.Builder(null, category.label, pending).build())
        }
        manager.notify(call.stamp, ASK_ID, note.build())
    }

    fun answered(context: Context, stamp: String, category: CallCategory) {
        CallBook.choose(context, stamp, category)
        context.getSystemService(NotificationManager::class.java)?.cancel(stamp, ASK_ID)
        CallSender.kick(context)
    }

    /**
     * Saves the call before USB debugging goes off, which ends the helper on the spot. Waits
     * for the file, at most [waitMs]; safe on the main thread.
     */
    fun saveBeforeHelperEnds(context: Context, waitMs: Long = 2_500L) {
        if (!recording) return
        val app = context.applicationContext
        thread(name = "save-call") {
            ModuleLog.log(app, MODULE, "saving before USB debugging goes off")
            Helper.request(app, "rec stop", waitMs.toInt())
        }.join(waitMs)
    }

    fun act(context: Context, action: String) {
        skipCall = true
        Helper.request(context, if (action == ACTION_DISCARD) "rec discard" else "rec stop", 30_000)
        kick.trySend(Unit)
    }

    private fun show(context: Context, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ON, "Call being recorded", NotificationManager.IMPORTANCE_LOW),
        )
        manager.notify(
            NOTICE_ID,
            Notification.Builder(context, CHANNEL_ON)
                .setSmallIcon(R.drawable.ic_call_record)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(button(context, "Stop", ACTION_STOP))
                .addAction(button(context, "Discard", ACTION_DISCARD))
                .build(),
        )
    }

    private fun button(context: Context, label: String, action: String): Notification.Action {
        val intent = Intent(context, CallReceiver::class.java).setAction(action)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, label, pending).build()
    }

    private fun alert(context: Context, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // No sound: it would play into the call.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "Call not recorded", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) },
        )
        manager.notify(
            ALERT_ID,
            Notification.Builder(context, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_call_record)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build(),
        )
    }

    const val ACTION_STOP = "app.pact.CALL_STOP"
    const val ACTION_DISCARD = "app.pact.CALL_DISCARD"
    const val ACTION_CATEGORY = "app.pact.CALL_CATEGORY"
}

/** Stop and Discard on the recording notification, and Family, Friends or Work after a call. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        thread {
            val app = context.applicationContext
            if (action == CallWatch.ACTION_CATEGORY) {
                val (stamp, name) = intent.data?.schemeSpecificPart.orEmpty().split("/", limit = 2) + listOf("", "")
                val category = CallCategory.entries.firstOrNull { it.name == name }
                if (category != null && CallBook.stampOf(stamp) != null) CallWatch.answered(app, stamp, category)
            } else {
                CallWatch.act(app, action)
            }
            pending.finish()
        }
    }
}
