package app.pact.macalert

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import app.pact.BuildConfig
import app.pact.util.ModuleLog
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sends each Instagram notification to the Mac over Tailscale. The Mac keeps the
 * list of people to watch and decides whether to alert, so no username lives here.
 * Address from pact.local.json (macAlertUrl); token in files/macalert/token.
 * While the Mac is asleep or away, notifications wait in files/macalert/pending.jsonl
 * (up to 50, for 12 hours) and go with the next one that gets through, or within 5 minutes.
 */
object MacAlert {
    const val MODULE = "mac-alerts"
    val PACKAGES = setOf("com.instagram.android")
    private const val PREFS = "pact_macalert"
    private val RETRY_SECONDS = longArrayOf(15, 60)
    private const val KEEP_MS = 12 * 60 * 60 * 1000L
    private const val KEEP_COUNT = 50
    private val worker = Executors.newSingleThreadScheduledExecutor()

    /** Content last sent per notification key, so an unchanged repost isn't sent twice. */
    private val sent = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>) = size > 64
    }

    fun forward(context: Context, sbn: StatusBarNotification) {
        if (BuildConfig.MAC_ALERT_URL.isBlank()) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val body = payload(sbn) ?: return
        val hash = body.toString().hashCode()
        synchronized(sent) {
            if (sent[sbn.key] == hash) return
            sent[sbn.key] = hash
        }
        body.put("when", sbn.postTime)
        val app = context.applicationContext
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        worker.execute { send(app, bytes, 0) }
    }

    private fun payload(sbn: StatusBarNotification): JSONObject? {
        val n = sbn.notification
        val extras = n.extras
        fun text(key: String) = extras.getCharSequence(key)?.toString()?.trim().orEmpty()
        val out = JSONObject()
        out.put("app", "instagram")
        out.put("channel", n.channelId.orEmpty())
        out.put("title", text(Notification.EXTRA_TITLE))
        out.put("text", text(Notification.EXTRA_TEXT))
        out.put("big", text(Notification.EXTRA_BIG_TEXT))
        out.put("sub", text(Notification.EXTRA_SUB_TEXT))
        out.put("conv", text(Notification.EXTRA_CONVERSATION_TITLE))
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        if (!lines.isNullOrEmpty()) out.put("lines", JSONArray(lines.takeLast(5).map { it.toString() }))
        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        if (style != null) {
            val messages = JSONArray()
            for (m in style.messages.takeLast(5)) {
                messages.put(JSONObject().put("from", m.person?.name?.toString().orEmpty()).put("text", m.text?.toString().orEmpty()))
            }
            out.put("messages", messages)
        }
        out.put("message", style != null || n.category == Notification.CATEGORY_MESSAGE || n.channelId.orEmpty().startsWith("ig_direct"))
        val empty = listOf("title", "text", "big", "sub", "conv").all { out.optString(it).isEmpty() } &&
            !out.has("lines") && !out.has("messages")
        return if (empty) null else out
    }

    private fun send(context: Context, body: ByteArray, attempt: Int) {
        val token = token(context)
        if (token == null) {
            note(context, ok = false, "no token in files/macalert/token")
            return
        }
        val reply = runCatching { post(token, body) }
        val code = reply.getOrNull()?.first
        when {
            code != null && code in 200..299 -> {
                val alerted = reply.getOrNull()?.second == "alert"
                note(context, ok = true, if (alerted) "sent, Mac alerted" else "sent")
                sendPending(context, token)
            }
            code == 401 -> note(context, ok = false, "the Mac refused the token")
            attempt < RETRY_SECONDS.size -> worker.schedule({ send(context, body, attempt + 1) }, RETRY_SECONDS[attempt], TimeUnit.SECONDS)
            else -> {
                keep(context, body)
                note(context, ok = false, if (code != null) "Mac answered http $code, kept for later" else "Mac not reachable, kept for later")
            }
        }
    }

    /** Sends what waited while the Mac was away. Called every 5 minutes and after each send. */
    fun flush(context: Context) {
        if (BuildConfig.MAC_ALERT_URL.isBlank()) return
        val app = context.applicationContext
        worker.execute { token(app)?.let { sendPending(app, it) } }
    }

    private fun sendPending(context: Context, token: String) {
        val waiting = pending(context)
        if (waiting.isEmpty()) return
        var sent = 0
        for ((i, line) in waiting.withIndex()) {
            val code = runCatching { post(token, line.toByteArray(Charsets.UTF_8)).first }.getOrNull()
            if (code == null || (code !in 200..299 && code != 400)) {
                pendingFile(context).writeText(waiting.drop(i).joinToString("\n", postfix = "\n"))
                if (sent > 0) note(context, ok = true, "sent $sent kept from earlier")
                return
            }
            sent += 1
        }
        pendingFile(context).delete()
        note(context, ok = true, "sent $sent kept from earlier")
    }

    private fun keep(context: Context, body: ByteArray) {
        val lines = pending(context) + String(body, Charsets.UTF_8)
        pendingFile(context).apply { parentFile?.mkdirs() }.writeText(lines.takeLast(KEEP_COUNT).joinToString("\n", postfix = "\n"))
    }

    /** Kept notifications younger than 12 hours, oldest first. */
    private fun pending(context: Context): List<String> {
        val cutoff = System.currentTimeMillis() - KEEP_MS
        return runCatching { pendingFile(context).readLines() }.getOrDefault(emptyList())
            .filter { it.isNotBlank() && (runCatching { JSONObject(it).optLong("when") }.getOrDefault(0L) > cutoff) }
    }

    private fun pendingFile(context: Context) = File(context.filesDir, "macalert/pending.jsonl")

    /** Answers (http status, reply text). */
    internal fun post(token: String, body: ByteArray, url: URL = URL(BuildConfig.MAC_ALERT_URL)): Pair<Int, String> {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            requestMethod = "POST"
            doOutput = true
            setFixedLengthStreamingMode(body.size)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return code to stream?.bufferedReader()?.readText().orEmpty().trim()
        } finally {
            conn.disconnect()
        }
    }

    internal fun token(context: Context): String? {
        val file = File(context.filesDir, "macalert/token")
        val token = runCatching { file.readText().trim() }.getOrNull() ?: return null
        return token.takeIf { it.length >= 16 }
    }

    private fun note(context: Context, ok: Boolean, text: String) {
        ModuleLog.log(context, MODULE, text)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(if (ok) "last_ok" else "last_fail", System.currentTimeMillis())
            .putString("last_note", text)
            .apply()
    }

    /** For the module status: (last success, last failure, last note). */
    fun lastResult(context: Context): Triple<Long, Long, String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Triple(prefs.getLong("last_ok", 0L), prefs.getLong("last_fail", 0L), prefs.getString("last_note", "").orEmpty())
    }

    fun hasToken(context: Context) = token(context) != null
}
