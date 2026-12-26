package app.pact.calls

import android.app.Notification
import android.app.Person
import android.content.Context
import app.pact.enforce.PactNotificationListener

/** Who a call is with. */
object Caller {
    /**
     * What a call's notification says. [who] is a person, or a group's name; [names] is every text
     * in it that could name someone, for the don't-record list. [shape] is safe to log.
     */
    class Seen(val who: String?, val names: List<String>, val group: Boolean, val shape: String)

    /** From the notification a call app shows during a call. [app] is its name as Android shows it, or null for any app. */
    fun fromNotification(context: Context, app: String?): Seen? {
        val packages = context.packageManager
        val shown = runCatching { PactNotificationListener.instance?.activeNotifications }.getOrNull() ?: return null
        for (sbn in shown) {
            if (sbn.packageName == context.packageName) continue
            val n = sbn.notification
            val isCall = n.category == Notification.CATEGORY_CALL || n.extras.getString(Notification.EXTRA_TEMPLATE).orEmpty().endsWith("CallStyle")
            if (!isCall || n.category == Notification.CATEGORY_MISSED_CALL) continue
            val label = runCatching { packages.getApplicationInfo(sbn.packageName, 0).loadLabel(packages).toString() }.getOrDefault("")
            if (app != null && app != "Phone" && !label.equals(app, ignoreCase = true)) continue
            @Suppress("DEPRECATION")
            val person = n.extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)?.name?.toString()
            val texts = listOf(person) + listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT, Notification.EXTRA_BIG_TEXT)
                .map { n.extras.getCharSequence(it)?.toString() }
            seen(texts, label)?.let { return it }
        }
        return null
    }

    /** [texts] are the person, title, text and smaller texts, in that order. */
    internal fun seen(texts: List<String?>, label: String): Seen? {
        val who = texts.take(2).firstNotNullOfOrNull { name(it, label) }
        val names = texts.mapNotNull { name(it, label) }.distinct()
        if (names.isEmpty()) return null
        val group = texts.any { it != null && GROUP.containsMatchIn(it) } || who != null && listed(who).size > 1
        return Seen(who, names, group, texts.joinToString(" | ") { shape(it) })
    }

    private val GROUP = Regex("\\bgroup (voice |video |audio )?call|\\d+ (others|people|participants)", RegexOption.IGNORE_CASE)
    private val PLAIN = setOf("ongoing", "incoming", "outgoing", "group", "voice", "video", "audio", "call", "calling", "ringing", "others", "other", "people", "participants", "and", "whatsapp")

    /** A text with every word that could be a name left out, to learn how an app words its calls. */
    internal fun shape(text: String?): String = text?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }
        ?.joinToString(" ") { word -> if (word.lowercase().trim(',', '.', '…') in PLAIN || word in setOf("&", "·", "-") || Regex("\\d{1,2}").matches(word)) word else if (word.endsWith(",")) "x," else "x" } ?: "none"

    /** "Priya, Dev & 2 others" is Priya and Dev. */
    internal fun listed(text: String): List<String> = text.split(Regex(",|&|\\band\\b|·|\\+(?=\\d{1,2}\\b)", RegexOption.IGNORE_CASE))
        .map { it.trim() }.filter { it.isNotEmpty() && !Regex("\\d+( (others?|more|people|participants))?", RegexOption.IGNORE_CASE).matches(it) }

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
