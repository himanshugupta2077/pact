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
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import app.pact.MainActivity
import app.pact.PactApp
import app.pact.R
import app.pact.helper.CallRecorder
import app.pact.helper.Exits
import app.pact.helper.Helper
import app.pact.modules.Module
import app.pact.util.ModuleLog
import app.pact.widget.ScreenWidget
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

    private enum class Via(val words: String) {
        APP("recorder app"), HELPER("helper");

        override fun toString() = words
    }

    /** Who is recording. Only the recorder app gets through payment mode. */
    @Volatile private var via = Via.HELPER

    /** A call that hasn't started recording yet, so its tries share one log. */
    private var trying: String? = null
    private var traced = 0
    private var around = ""
    private val said = HashSet<String>()
    private var unanswered = 0
    private var blockedSince = 0L
    private var blockTold = false

    /** Stop or Discard was tapped: leave the rest of this call alone. */
    @Volatile private var skipCall = false

    fun folder(context: Context): File = File(context.getExternalFilesDir(null), "calls")

    suspend fun watch(app: PactApp) {
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        if (Build.VERSION.SDK_INT < 31) return
        audio.addOnModeChangedListener(Executor { it.run() }) { kick.trySend(Unit) }
        ModuleLog.log(app, MODULE, "Pact started, ${Exits.installed(app)}, ${Exits.last(app)}")
        runCatching { pickUp(app) }.onFailure { ModuleLog.log(app, MODULE, "could not pick up: $it") }
        var warned = false
        while (true) {
            val inCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
            runCatching {
                when {
                    recording -> follow(app)
                    !inCall -> {
                        skipCall = false
                        warned = false
                        trying?.let { CallLogbook.add(app, it, "the call ended without a recording") }
                        trying = null
                        around = ""
                        said.clear()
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
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                ModuleLog.log(app, MODULE, "ERROR ${it.stackTraceToString().take(800).replace('\n', ' ')}")
            }
            withTimeoutOrNull(if (recording || inCall) 2_000L else 60_000L) { kick.receive() }
        }
    }

    /** Null when it started, else why not. */
    private fun start(app: PactApp): String? {
        // One log a call, however many tries it takes.
        val stamp = trying ?: CallBook.stamp(LocalDateTime.now()).also {
            trying = it
            CallLogbook.add(app, it, "call seen, ${CallLogbook.battery(app)}")
        }
        logSurroundings(app, stamp)
        if (onList(app, stamp, null)) {
            leaveAlone(app, stamp)
            trying = null
            CallBook.remove(app, stamp)
            return null
        }
        val folder = folder(app).apply { mkdirs() }
        val problem = startInApp(app, stamp, folder)?.let { first ->
            logChange(app, stamp, "recorder app", first)
            startInHelper(app, stamp, folder)
        }
        if (problem != null) {
            logChange(app, stamp, "NOT RECORDING", problem)
            return problem
        }
        recording = true
        current = stamp
        trying = null
        traced = 0
        remember(app)
        // Already there, so a recording that is cut off still knows its call.
        CallBook.update(app, stamp) { it }
        ModuleLog.log(app, MODULE, "started ($via)")
        CallLogbook.add(app, stamp, "recording started by the $via")
        show(app, "Recording this call", "")
        return null
    }

    /** The recorder app writes into a file Pact opens, so the audio is Pact's whatever happens. */
    private fun startInApp(app: PactApp, stamp: String, folder: File): String? {
        val state = RecorderApp.ask(app, "ping", 3_000) ?: return "not there"
        if (state != "ready") return state
        val file = File(folder, "$stamp.aac")
        fun begin() = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
                .use { RecorderApp.ask(app, "rec start", 5_000, it) }
        }.getOrElse { "failed: $it" }
        var reply = begin()
        if (reply == "already recording") {
            // One Pact lost track of. Its audio stays, and is finished after this call.
            CallLogbook.add(app, stamp, "the recorder app was still recording: ${RecorderApp.ask(app, "rec stop")}")
            reply = begin()
        }
        if (reply == "recording") {
            via = Via.APP
            CallLogbook.add(app, stamp, "recorder app: ${RecorderApp.ask(app, "about", 3_000)}")
            return null
        }
        // It may still be starting: the helper takes over, so end that one.
        if (reply == null) RecorderApp.ask(app, "rec discard", 2_000)
        file.delete()
        return reply ?: "no answer"
    }

    private fun startInHelper(app: PactApp, stamp: String, folder: File): String? {
        val command = "rec start ${File(folder, stamp).path}"
        val reply = Helper.request(app, command) ?: run {
            val state = Helper.ensureRunning(app, "a call started")
            if (state != "started" && state != "running") return "Helper is off: $state"
            Helper.request(app, command) ?: return "Helper did not answer"
        }
        if (reply != "recording" && reply != "already recording") return reply
        via = Via.HELPER
        return null
    }

    /** One command to whichever is recording. */
    private fun ask(context: Context, command: String, waitMs: Int): String? =
        if (via == Via.APP) RecorderApp.ask(context, command, waitMs) else Helper.request(context, command, waitMs)

    /** A Pact that restarts during a call still knows which recording is whose. */
    private fun remember(context: Context) {
        context.getSharedPreferences("pact_calls", Context.MODE_PRIVATE).edit()
            .putString("current", current).putString("via", via.name).commit()
    }

    /** After Pact restarted: a recording still going is followed, one that ended meanwhile is finished. */
    private suspend fun pickUp(app: PactApp) {
        val prefs = app.getSharedPreferences("pact_calls", Context.MODE_PRIVATE)
        current = prefs.getString("current", null)
        via = Via.entries.firstOrNull { it.name == prefs.getString("via", null) } ?: Via.HELPER
        val stamp = current
        if (stamp == null) {
            recording = Helper.request(app, "rec status", 3_000)?.startsWith("recording ") == true
            if (recording) via = Via.HELPER
        } else {
            CallLogbook.add(app, stamp, "Pact restarted during this recording")
            recording = true
            // The lines from before are here twice rather than missing.
            traced = 0
            follow(app)
        }
        if (!recording) CallRecorder.finishLeftovers(folder(app))
    }

    private fun logSurroundings(app: PactApp, stamp: String) {
        val now = CallLogbook.surroundings(app)
        if (now != around) CallLogbook.add(app, stamp, now)
        around = now
    }

    private fun logChange(app: PactApp, stamp: String, what: String, value: String) {
        val line = "$what: $value"
        if (line !in said) CallLogbook.add(app, stamp, line)
        said += line
    }

    private fun collect(app: PactApp, stamp: String) {
        val lines = ask(app, "rec trace $traced", 3_000)?.takeIf { it.startsWith("trace ") }?.removePrefix("trace ")
            ?.split("\t")?.filter { it.isNotEmpty() } ?: return
        traced += lines.size
        CallLogbook.addRecorder(app, stamp, lines)
        lines.lastOrNull { " your mic: " in it }?.let { line ->
            blockedSince = if (line.endsWith("blocked by Android")) SystemClock.elapsedRealtime() else 0L
        }
    }

    private suspend fun follow(app: PactApp) {
        val reply = ask(app, "rec status", 3_000)
        val stamp = current
        if (stamp != null) {
            collect(app, stamp)
            logSurroundings(app, stamp)
        }
        if (reply != null && reply.startsWith("recording ")) {
            unanswered = 0
            if (blockedSince > 0 && !blockTold && SystemClock.elapsedRealtime() - blockedSince > 10_000) {
                blockTold = true
                alert(app, "Android is blocking your mic", "The recording has only the other side right now. Another app may be using the mic.")
            }
            val parts = reply.split(" ", limit = 5)
            if (stamp != null && onList(app, stamp, parts.getOrNull(4).orEmpty().ifEmpty { null })) {
                leaveAlone(app, stamp)
                ask(app, "rec discard", 30_000)
                kick.trySend(Unit)
                return
            }
            val seconds = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            if (stamp != null) learn(app, stamp, parts.getOrNull(4).orEmpty())
            show(app, "Recording ${parts.getOrNull(4).orEmpty().ifEmpty { "this call" }}", "%d:%02d".format(seconds / 60, seconds % 60))
            return
        }
        // One missed answer is not a dead recorder: its file must be left alone while it writes.
        if (reply == null && via == Via.APP && RecorderApp.isAlive() && ++unanswered < 5) {
            if (stamp != null) CallLogbook.add(app, stamp, "the recorder app did not answer ($unanswered)")
            return
        }
        // Between the last frame and the saved file the helper is briefly busy.
        if (reply == null) delay(500)
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
        val result = if (via == Via.APP && stamp != null) finish(app, stamp, reply) else
            reply ?: "the helper stopped during the call; what it had is finished with the next one"
        ModuleLog.log(app, MODULE, result.replace(folder(app).path + "/", ""))
        // Stretches where your side is missing, and whether Android did it.
        val mic = if (reply == null) null else ask(app, "rec mic", 3_000)
        val missing = mic?.takeIf { it != "ok" && it != "unknown" }.orEmpty()
        if (missing.isNotEmpty()) ModuleLog.log(app, MODULE, "your mic, seconds: $missing")
        recording = false
        current = null
        around = ""
        said.clear()
        unanswered = 0
        blockedSince = 0
        blockTold = false
        remember(app)
        if (reply == "discarded" && stamp != null) {
            CallBook.remove(app, stamp)
            CallLogbook.add(app, stamp, "result: discarded")
        }
        // The recorder app wasn't there for this call, or not to its end: have it ready for the next.
        if (via == Via.HELPER || result.startsWith("the recorder app stopped")) app.kickHelper("a call ended")
        if (stamp != null && reply != "discarded") {
            CallBook.update(app, stamp) { it.copy(mic = missing) }
            CallLogbook.add(app, stamp, "result: ${result.replace(folder(app).path + "/", "")}; your mic: ${mic ?: "not known"}; name ${if (CallBook.get(app, stamp).who.isEmpty()) "not seen" else "seen"} during the call")
            // An unanswered call is not worth a question.
            CallSender.afterCall(app, stamp, ask = reply?.startsWith("saved") == true)
        }
        when {
            reply == null || reply.startsWith("failed") || result.startsWith("the recorder app stopped") -> alert(app, "Call recording was cut off", result.replace(folder(app).path + "/", ""))
            reply.startsWith("far side silent") -> alert(app, "Only your side was recorded", "The other side of the last call was silent.")
        }
    }

    /**
     * Puts the recorder app's audio in an .m4a. Only what it says isn't a call is dropped: one that
     * died comes back knowing nothing ("idle"), and what it had recorded stays.
     */
    private fun finish(app: PactApp, stamp: String, reply: String?): String {
        val audio = File(folder(app), "$stamp.aac")
        if (reply in DROPPED || audio.length() == 0L) {
            audio.delete()
            return reply ?: "the recorder app stopped before anything was recorded"
        }
        val died = reply == null || ("saved " !in reply && !reply.startsWith("failed"))
        if (died) CallLogbook.add(app, stamp, "the recorder app said ${reply ?: "nothing"}; ${RecorderApp.ask(app, "about", 3_000) ?: "and is gone"}")
        val label = reply?.substringAfter("saved ", "")?.ifEmpty { null } ?: CallRecorder.fileLabel(CallBook.get(app, stamp).app.ifEmpty { "Cut-off" })
        val target = File(folder(app), "$stamp-$label.m4a")
        val kept = if (CallRecorder.wrap(audio, target)) target else audio
        return when {
            died -> "the recorder app stopped during the call; kept ${kept.name}"
            reply!!.startsWith("failed") -> "$reply; kept ${kept.name}"
            else -> reply.substringBeforeLast("saved ") + "saved ${kept.name}"
        }
    }

    /** Notes the app and, from the call's own notification, who it is with. */
    private fun learn(app: PactApp, stamp: String, label: String) {
        if (label.isEmpty()) return
        val known = CallBook.get(app, stamp)
        if (known.app == label && known.who.isNotEmpty()) return
        // Phone calls are looked up in the call log afterwards, which also has the number.
        val seen = if (label == "Phone" || known.who.isNotEmpty()) null else Caller.fromNotification(app, label)
        val who = known.who.ifEmpty { seen?.who.orEmpty() }
        if (known.app != label || who != known.who) CallBook.update(app, stamp) { it.copy(app = label, who = who, group = seen?.group ?: it.group) }
    }

    /** Whether the call that is on is with someone on the don't-record list, as far as its notification tells. */
    private fun onList(app: PactApp, stamp: String, label: String?): Boolean {
        val seen = Caller.fromNotification(app, label) ?: return false
        logChange(app, stamp, "call notification", seen.shape + if (seen.group) " (a group)" else "")
        return NotRecorded.covers(app, CallBook.startMs(stamp), seen.names)
    }

    /** Not a word on screen: the call simply isn't recorded. */
    private fun leaveAlone(app: PactApp, stamp: String) {
        skipCall = true
        CallLogbook.add(app, stamp, "not recorded: they are on the don't-record list")
        ModuleLog.log(app, MODULE, "not recorded: on the don't-record list")
    }

    fun dismissQuestion(context: Context, stamp: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(stamp, ASK_ID)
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
            .setContentText("Their calls go in this folder on your Mac. Tap to not record them.")
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 3, Intent(context, MainActivity::class.java).putExtra(ScreenWidget.EXTRA_OPEN, "recordings"),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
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
     * for the file, at most [waitMs]; safe on the main thread. The recorder app just carries on.
     */
    fun saveBeforeHelperEnds(context: Context, waitMs: Long = 2_500L) {
        if (!recording || via == Via.APP) return
        val app = context.applicationContext
        thread(name = "save-call") {
            ModuleLog.log(app, MODULE, "saving before USB debugging goes off")
            Helper.request(app, "rec stop", waitMs.toInt())
        }.join(waitMs)
    }

    fun act(context: Context, action: String) {
        skipCall = true
        current?.let { CallLogbook.add(context, it, if (action == ACTION_DISCARD) "Discard was tapped" else "Stop was tapped") }
        ask(context, if (action == ACTION_DISCARD) "rec discard" else "rec stop", 30_000)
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

    /** The only answers that let a recording go. */
    private val DROPPED = setOf("discarded", "not a call", "nothing recorded")

    const val ACTION_STOP = "app.pact.CALL_STOP"
    const val ACTION_DISCARD = "app.pact.CALL_DISCARD"
    const val ACTION_CATEGORY = "app.pact.CALL_CATEGORY"
    const val ACTION_SEND = "app.pact.CALL_SEND"
}

/** Stop and Discard on the recording notification, Family, Friends or Work after a call, and the alarm to send again. */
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
            } else if (action == CallWatch.ACTION_SEND) {
                CallSender.kick(app)
            } else {
                CallWatch.act(app, action)
            }
            pending.finish()
        }
    }
}
