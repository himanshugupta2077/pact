package app.pact.calls

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import app.pact.BuildConfig
import app.pact.helper.Helper
import app.pact.helper.M4a
import app.pact.macalert.MacAlert
import app.pact.util.ModuleLog
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Copies finished recordings to the Mac over Tailscale, in pieces so a dropped connection carries
 * on where it was. The Mac files and transcribes them. The phone keeps its copy. Same address and
 * token as the Instagram alerts, but its own thread, so an alert never waits behind a call.
 */
object CallSender {
    /** The Mac's listener takes at most 64 KB a request. */
    private const val PIECE = 48 * 1_024
    private const val LOG = 60 * 1_024
    private const val AGAIN_MS = 10 * 60_000L
    private val worker = Executors.newSingleThreadExecutor()
    private val queued = AtomicBoolean()

    /** Sends whatever the Mac doesn't have yet. After each call, after a category is picked, and every 5 minutes. */
    fun kick(context: Context) {
        if (BuildConfig.MAC_ALERT_URL.isBlank() || !queued.compareAndSet(false, true)) return
        val app = context.applicationContext
        worker.execute {
            queued.set(false)
            // A sleeping phone would stop halfway.
            val awake = app.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pact:send-calls")
            awake?.acquire(AGAIN_MS)
            runCatching { sendDeletions(app) }.onFailure { ModuleLog.log(app, CallWatch.MODULE, "not deleted on the Mac yet: ${it.message ?: it.javaClass.simpleName}") }
            runCatching { sendAll(app) }.onFailure { ModuleLog.log(app, CallWatch.MODULE, "not copied: ${it.message ?: it.javaClass.simpleName}") }
            runCatching { sendLogs(app) }
            runCatching { again(app) }
            runCatching { awake?.release() }
        }
    }

    /** The five-minute round stops while the phone sleeps. A work call still waiting wakes it for another try. */
    private fun again(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val due = PendingIntent.getBroadcast(
            context, 4, Intent(context, CallReceiver::class.java).setAction(CallWatch.ACTION_SEND),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val waits = files(context).any { file ->
            CallBook.stampOf(file.name)?.let { stamp -> CallBook.get(context, stamp).let { !it.sent && it.category == CallCategory.WORK.label && !skipped(it, file) } } == true
        }
        if (!waits) return alarms.cancel(due)
        val at = SystemClock.elapsedRealtime() + AGAIN_MS
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, due)
        else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, due)
    }

    /** Works out who the call was with, asks which folder they belong in if that is new, then sends it. */
    fun afterCall(context: Context, stamp: String, ask: Boolean) {
        val app = context.applicationContext
        worker.execute {
            // The phone app writes its log a moment after the call.
            Thread.sleep(4_000)
            runCatching {
                val file = files(app).firstOrNull { it.name.startsWith(stamp) } ?: return@runCatching
                val call = identify(app, stamp, file)
                if (letGo(app, call, file)) return@runCatching
                CallLogbook.add(app, stamp, "caller ${if (call.who.isEmpty()) "not known" else "known"}, number ${if (call.number.isEmpty()) "not known" else "known"}, ${call.category.ifEmpty { "not sorted" }}")
                ModuleLog.log(app, CallWatch.MODULE, "$stamp: caller ${if (call.who.isEmpty()) "not known" else "known"}, ${call.category.ifEmpty { "not sorted" }}")
                val keys = CallBook.keys(call.who, call.number)
                val before = CallBook.all(app).any { it.asked && CallBook.keys(it.who, it.number).any(keys::contains) }
                if (ask && call.category.isEmpty() && keys.isNotEmpty() && !before) {
                    CallBook.update(app, stamp) { it.copy(asked = true) }
                    CallLogbook.add(app, stamp, "asked who it was")
                    CallWatch.ask(app, call)
                }
            }
        }
        kick(app)
    }

    fun waiting(context: Context): Int = files(context).count { file ->
        CallBook.stampOf(file.name)?.let { stamp -> CallBook.get(context, stamp).let { !it.sent && !skipped(it, file) } } == true
    }

    private fun files(context: Context) =
        CallWatch.folder(context).listFiles { f -> f.name.endsWith(".m4a") }.orEmpty().sortedBy { it.name }

    /** One call can have left two files, so what is skipped is a file. */
    private fun skipped(call: CallBook.Call, file: File) = call.skip == file.name

    private fun sendAll(context: Context) {
        val token = MacAlert.token(context) ?: return
        for (file in files(context)) {
            if (CallWatch.recording) return
            val stamp = CallBook.stampOf(file.name) ?: continue
            var call = CallBook.get(context, stamp)
            // The helper was off when this one was looked up.
            if (call.sent && call.app == "Phone" && call.number.isEmpty() && !call.lookedUp && Helper.isRunning(context)) {
                val found = identify(context, stamp, file)
                call = CallBook.update(context, stamp) { it.copy(lookedUp = true, told = it.told && found.who == call.who && found.category == call.category) }
            }
            if (call.sent && call.told || skipped(call, file)) continue
            // The Mac is asleep or away: everything waits for the next round.
            runCatching { request(token, "GET", "id=${enc(file.nameWithoutExtension)}") }.getOrNull() ?: return
            if (!call.sent) send(context, token, file, stamp) else tell(context, token, file, stamp)
        }
    }

    /**
     * The log of each call, and Pact's own by the day, whenever they have changed. The Mac keeps
     * the newest of each, so the phone may trim its own.
     */
    private fun sendLogs(context: Context) {
        val token = MacAlert.token(context) ?: return
        if (CallWatch.recording) return
        val sent = context.getSharedPreferences("pact_call_logs", Context.MODE_PRIVATE)
        fun send(name: String, text: String) {
            val mark = text.hashCode()
            if (text.isEmpty() || sent.contains(name) && sent.getInt(name, 0) == mark) return
            // The end matters most when one is too long.
            request(token, "POST", "log=${enc(name)}", text.toByteArray(Charsets.UTF_8).let { if (it.size > LOG) it.copyOfRange(it.size - LOG, it.size) else it })
            sent.edit().putInt(name, mark).apply()
        }
        for (file in CallLogbook.folder(context).listFiles().orEmpty().sortedBy { it.name }) send(file.name.removeSuffix(".txt"), file.readText())
        val lines = listOf(CallWatch.MODULE, "helper").flatMap { module ->
            File(context.filesDir, "$module.log").takeIf { it.exists() }?.readLines().orEmpty().map { it.take(25) + " $module" + it.drop(25) }
        }.sorted()
        for (day in listOf(LocalDate.now().minusDays(1), LocalDate.now())) {
            send("day-$day", lines.filter { it.startsWith(day.toString()) }.joinToString("\n"))
        }
    }

    private fun send(context: Context, token: String, file: File, stamp: String) {
        // Kept until the Mac has it all: made again it would differ by its date, and start from zero.
        val clean = File(context.cacheDir, "to-send-${file.name}")
        try {
            if (!clean.exists()) M4a.clean(file, clean)
        } catch (e: M4a.NoIndex) {
            CallBook.update(context, stamp) { it.copy(skip = file.name) }
            return ModuleLog.log(context, CallWatch.MODULE, "$stamp: ${file.name.drop(20)} was never finished, not copied")
        }
        val call = identify(context, stamp, file)
        if (letGo(context, call, file)) return
        // The call log can't be asked, so this may be someone on the list: it stays here for now.
        if (call.app == "Phone" && call.who.isEmpty() && NotRecorded.all(context).isNotEmpty() && !Helper.isRunning(context)) return
        if (CallBook.held(call) && NotRecorded.all(context).isNotEmpty()) return
        val id = "id=${enc(file.nameWithoutExtension)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(clean.readBytes()).joinToString("") { "%02x".format(it) }
        var answer = request(token, "GET", id)
        val began = SystemClock.elapsedRealtime()
        CallLogbook.add(context, stamp, "copying ${clean.length() / 1_024} KB, the Mac has ${answer.removePrefix("have ")}")
        RandomAccessFile(clean, "r").use { audio ->
            var restarts = 0
            while (answer != "stored") {
                val have = answer.removePrefix("have ").toLongOrNull() ?: error("the Mac answered $answer")
                if (CallWatch.recording) return
                answer = if (have < audio.length()) {
                    audio.seek(have)
                    val piece = ByteArray(minOf(PIECE.toLong(), audio.length() - have).toInt()).also { audio.readFully(it) }
                    request(token, "POST", "$id&offset=$have", piece)
                } else {
                    // "have 0" after this means the Mac's copy did not match.
                    if (restarts > 0) CallLogbook.add(context, stamp, "the Mac's copy did not match, starting over")
                    if (restarts++ == 2) {
                        clean.delete()
                        error("the copy on the Mac keeps coming out different")
                    }
                    request(token, "POST", "$id&sha256=$digest", about(call))
                }
            }
        }
        // Deleted while it was being copied: the Mac is told next.
        if (!file.exists()) return
        CallBook.update(context, stamp) { it.copy(sent = true, told = same(it, call)) }
        ModuleLog.log(context, CallWatch.MODULE, "$stamp copied to the Mac")
        CallLogbook.add(context, stamp, "copied to the Mac in ${(SystemClock.elapsedRealtime() - began) / 1_000} s")
        clean.delete()
    }

    private fun tell(context: Context, token: String, file: File, stamp: String) {
        val call = CallBook.get(context, stamp)
        request(token, "POST", "id=${enc(file.nameWithoutExtension)}&about=1", about(call))
        if (file.exists()) CallBook.update(context, stamp) { it.copy(told = same(it, call)) }
    }

    /** What the Mac was told is still so. */
    private fun same(now: CallBook.Call, told: CallBook.Call) = now.category == told.category && now.comment == told.comment

    /** Deletes a call with someone on the don't-record list, found out after it ended. */
    private fun letGo(context: Context, call: CallBook.Call, file: File): Boolean {
        if (call.sent || !NotRecorded.covers(context, CallBook.startMs(call.stamp), listOf(call.who), call.number)) return false
        CallShelf.drop(context, call.stamp, file)
        CallLogbook.add(context, call.stamp, "deleted: they are on the don't-record list")
        ModuleLog.log(context, CallWatch.MODULE, "${call.stamp} deleted: on the don't-record list")
        return true
    }

    // Deleted here, so gone from the Mac too

    private fun deletions(context: Context) = context.getSharedPreferences("pact_call_deletions", Context.MODE_PRIVATE)

    /** Remembers to delete [id] on the Mac, which may be asleep for a while. */
    @Synchronized
    fun forget(context: Context, id: String) {
        deletions(context).edit().putBoolean(id, true).commit()
    }

    private fun sendDeletions(context: Context) {
        val waiting = deletions(context)
        for (id in waiting.all.keys.sorted()) {
            val token = MacAlert.token(context) ?: return
            val answer = request(token, "POST", "id=${enc(id)}&delete=1", ByteArray(0))
            waiting.edit().remove(id).commit()
            ModuleLog.log(context, CallWatch.MODULE, "${id.take(19)} on the Mac: $answer")
        }
    }

    /** Fills in what is still missing: the app from the file's name, and who from the phone's call log. */
    fun identify(context: Context, stamp: String, file: File): CallBook.Call {
        var call = CallBook.get(context, stamp)
        val app = call.app.ifEmpty { file.nameWithoutExtension.drop(20).takeIf { it != "Cut-off" }.orEmpty().ifEmpty { "Call" } }
        var who = call.who
        var number = call.number
        if (app == "Phone" && number.isEmpty()) {
            Helper.request(context, "rec caller ${CallBook.startMs(stamp)}", 10_000)?.let { reply ->
                val (found, name) = Caller.parse(reply) ?: return@let
                number = found
                who = name.ifEmpty { found }
            }
        }
        val category = call.category.ifEmpty { CallBook.categoryOf(context, app, who, number) }
        call = CallBook.update(context, stamp) { it.copy(app = app, who = who, number = number, category = category) }
        return call
    }

    private fun about(call: CallBook.Call): ByteArray = JSONObject()
        .put("app", call.app).put("start", CallBook.startMs(call.stamp) / 1_000)
        .apply {
            if (call.who.isNotEmpty()) put("who", call.who)
            if (call.category.isNotEmpty()) put("category", call.category)
            if (call.mic.isNotEmpty()) put("mic", call.mic)
            // Empty too, so a comment taken away goes there as well.
            put("comment", call.comment)
        }.toString().toByteArray(Charsets.UTF_8)

    private fun enc(text: String) = URLEncoder.encode(text, "UTF-8")

    private fun request(token: String, method: String, query: String, body: ByteArray? = null): String {
        val conn = (URL(URL(BuildConfig.MAC_ALERT_URL), "/call?$query").openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 10_000
            requestMethod = method
            setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                doOutput = true
                setFixedLengthStreamingMode(body.size)
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            check(code == 200) { "the Mac answered http $code" }
            return conn.inputStream.bufferedReader().readText().trim()
        } finally {
            conn.disconnect()
        }
    }
}
