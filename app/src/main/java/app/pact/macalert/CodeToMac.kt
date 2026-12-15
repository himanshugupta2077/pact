package app.pact.macalert

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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
 * Texts come straight from Android ([CodeReceiver]), so the messages app's own
 * notifications can be off. Pact can only see texts as they arrive, not the inbox.
 */
object CodeToMac {
    const val MODULE = "code-to-mac"
    private const val PREFS = "pact_codetomac"
    private val RETRY_SECONDS = longArrayOf(2, 5, 15, 30)
    private val worker = Executors.newSingleThreadScheduledExecutor()

    fun forward(context: Context, from: String, text: String) {
        if (BuildConfig.MAC_ALERT_URL.isBlank()) return
        val app = context.applicationContext
        val code = CodeFinder.find(text)
        if (code == null) {
            worker.execute { ModuleLog.log(app, MODULE, "a text without a code") }
            return
        }
        val body = JSONObject().put("code", code).put("from", from).put("when", System.currentTimeMillis())
            .toString().toByteArray(Charsets.UTF_8)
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

    fun canReadTexts(context: Context) =
        context.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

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
