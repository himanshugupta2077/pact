package app.pact.calls

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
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
import java.time.format.DateTimeFormatter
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
    private const val ALERT_ID = 4732

    private val kick = Channel<Unit>(Channel.CONFLATED)

    /** What the helper last said it was doing. */
    @Volatile var recording = false
        private set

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
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss"))
        val folder = folder(app).apply { mkdirs() }
        val command = "rec start ${File(folder, stamp).path}"
        val reply = Helper.request(app, command) ?: run {
            val state = Helper.ensureRunning(app, "a call started")
            if (state != "started" && state != "running") return "Helper is off: $state"
            Helper.request(app, command) ?: return "Helper did not answer"
        }
        if (reply != "recording" && reply != "already recording") return reply
        recording = true
        ModuleLog.log(app, MODULE, "started")
        show(app, "Recording this call", "")
        return null
    }

    private suspend fun follow(app: PactApp) {
        val reply = Helper.request(app, "rec status", 3_000)
        if (reply != null && reply.startsWith("recording ")) {
            val parts = reply.split(" ", limit = 5)
            val seconds = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            show(app, "Recording ${parts.getOrNull(4).orEmpty().ifEmpty { "this call" }}", "%d:%02d".format(seconds / 60, seconds % 60))
            return
        }
        // Between the last frame and the saved file the helper is briefly busy.
        if (reply == null) delay(500)
        recording = false
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
        val result = reply ?: "the helper stopped during the call; what it had is finished with the next one"
        ModuleLog.log(app, MODULE, result.replace(folder(app).path + "/", ""))
        when {
            reply == null || reply.startsWith("failed") -> alert(app, "Call recording was cut off", result)
            reply.startsWith("far side silent") -> alert(app, "Only your side was recorded", "The other side of the last call was silent.")
        }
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
}

/** Stop and Discard on the recording notification. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pending = goAsync()
        thread {
            CallWatch.act(context.applicationContext, action)
            pending.finish()
        }
    }
}
