package app.pact.macalert

import android.app.AppOpsManager
import android.app.Notification
import android.content.Context
import android.os.Build
import android.provider.Telephony
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import app.pact.BuildConfig
import app.pact.util.ModuleLog
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * Sends the one-time code in a new text message to the Mac, which copies it.
 * Only the code and the sender leave the phone, never the message. The same Mac
 * address and token as [MacAlert]. A code is no use late, so one that can't be
 * delivered within about a minute is dropped, not kept.
 *
 * Reads the messages app's notification, so Pact needs no SMS permission. Android 15+
 * hides codes from notification listeners unless this is granted, once, from the Mac:
 * `adb shell cmd appops set app.pact RECEIVE_SENSITIVE_NOTIFICATIONS allow`
 */
object CodeToMac {
    const val MODULE = "code-to-mac"
    private const val PREFS = "pact_codetomac"
    private const val FRESH_MS = 2 * 60 * 1000L
    private val RETRY_SECONDS = longArrayOf(2, 5, 15, 30)
    private val worker = Executors.newSingleThreadScheduledExecutor()

    /** Codes already sent, as "message time + code": the app reposts its notification. */
    private val sent = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>) = size > 32
    }

    fun handles(context: Context, pkg: String) =
        pkg == runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()

    fun forward(context: Context, sbn: StatusBarNotification) {
        if (BuildConfig.MAC_ALERT_URL.isBlank()) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val last = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }
            .getOrNull()?.messages?.lastOrNull()
        val text = last?.text?.toString()
            ?: n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: return
        val at = last?.timestamp?.takeIf { it > 0L } ?: sbn.postTime
        if (System.currentTimeMillis() - at > FRESH_MS) return
        val code = CodeFinder.find(text) ?: return
        synchronized(sent) { if (sent.put("$at $code", true) != null) return }

        val from = last?.person?.name?.toString()?.takeIf { it.isNotBlank() } ?: title
        val body = JSONObject().put("code", code).put("from", from).put("when", at).toString().toByteArray(Charsets.UTF_8)
        val app = context.applicationContext
        worker.execute { send(app, body, 0) }
    }

    private fun send(context: Context, body: ByteArray, attempt: Int) {
        val token = MacAlert.token(context) ?: return note(context, ok = false, "no token in files/macalert/token")
        val reply = runCatching { MacAlert.post(token, body, URL(URL(BuildConfig.MAC_ALERT_URL), "/code")) }.getOrNull()
        when {
            reply != null && reply.first in 200..299 ->
                note(context, ok = true, if (reply.second == "copied") "copied on the Mac" else "the Mac answered ${reply.second}")
            reply?.first == 401 -> note(context, ok = false, "the Mac refused the token")
            attempt < RETRY_SECONDS.size ->
                worker.schedule({ send(context, body, attempt + 1) }, RETRY_SECONDS[attempt], TimeUnit.SECONDS)
            reply != null -> note(context, ok = false, "Mac answered http ${reply.first}, dropped")
            else -> note(context, ok = false, "Mac not reachable, dropped")
        }
    }

    /** False while Android hides codes from Pact. */
    fun canReadCodes(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 35) return true
        val ops = context.getSystemService(AppOpsManager::class.java)
        return runCatching {
            ops.unsafeCheckOpNoThrow("android:receive_sensitive_notifications", context.applicationInfo.uid, context.packageName) ==
                AppOpsManager.MODE_ALLOWED
        }.getOrDefault(true)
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
}
