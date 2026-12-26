package app.pact.calls

import android.app.Notification
import android.app.Person
import android.content.Context
import app.pact.enforce.PactNotificationListener

/** Who a call is with. */
object Caller {
    /** From the notification a call app shows during a call, or null. [app] is the app's name as Android shows it. */
    fun fromNotification(context: Context, app: String): String? {
        val packages = context.packageManager
        val shown = runCatching { PactNotificationListener.instance?.activeNotifications }.getOrNull() ?: return null
        for (sbn in shown) {
            if (sbn.packageName == context.packageName) continue
            val n = sbn.notification
            val isCall = n.category == Notification.CATEGORY_CALL || n.extras.getString(Notification.EXTRA_TEMPLATE).orEmpty().endsWith("CallStyle")
            if (!isCall) continue
            val label = runCatching { packages.getApplicationInfo(sbn.packageName, 0).loadLabel(packages).toString() }.getOrDefault("")
            if (app != "Phone" && !label.equals(app, ignoreCase = true)) continue
            @Suppress("DEPRECATION")
            val person = n.extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)?.name?.toString()
            name(person, label)?.let { return it }
            name(n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(), label)?.let { return it }
        }
        return null
    }

    /** Null for a title that only says it is a call. */
    internal fun name(text: String?, label: String): String? {
        val clean = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val plain = clean.lowercase()
        if (plain == label.lowercase() || plain in setOf("ongoing call", "incoming call", "calling", "calling…", "ringing", "ringing…", "call in progress")) return null
        if (Regex("(ongoing|incoming|outgoing)( whatsapp)?( voice| video| audio)? call").matches(plain)) return null
        return clean.take(80)
    }

    /** The helper's "caller <number>\t<saved name>". */
    internal fun parse(reply: String): Pair<String, String>? {
        if (!reply.startsWith("caller ")) return null
        val parts = reply.removePrefix("caller ").split("\t", limit = 2)
        return Pair(parts[0].trim(), parts.getOrElse(1) { "" }.trim())
    }
}
