package app.pact.outbox

import org.json.JSONArray
import org.json.JSONObject

/** One message an AI drafted, as the Mac's Outbox reports it. Times are seconds since 1970. */
data class Draft(
    val id: String,
    val created: Double? = null,
    val updated: Double? = null,
    val origin: String? = null,
    val channel: String? = null,
    val toName: String? = null,
    val about: String? = null,
    val theirMessage: String? = null,
    val note: String? = null,
    /** What the AI wrote. */
    val draft: String = "",
    /** What you saved or sent, once you changed or sent it. */
    val final: String? = null,
    val status: String = "pending",
    val sentAt: Double? = null,
    val file: String? = null,
    val error: String? = null,
    val edited: Boolean = false,
    /** Slack, to one known person: the Mac can post it. Anything else is copied and sent by hand. */
    val canSend: Boolean = false,
    /** Why it may not be needed any more. */
    val stale: String? = null,
    val threadTs: String? = null,
    val task: String? = null,
    val category: String? = null,
    val people: List<String> = emptyList(),
    /** What you told the AI to change, oldest first. */
    val told: List<String> = emptyList(),
) {
    val pending: Boolean get() = status == "pending" || status == "sending"
    val who: String get() = toName.filled() ?: "Unknown"

    /** Same people in any order and spelling ("A + B", "B and A") share one row. */
    val personKey: String
        get() = people.map { it.lowercase() }.sorted().joinToString("+").ifEmpty { who.lowercase() }

    val tags: List<Tag>
        get() = buildList {
            category.filled()?.let { add(Tag(Tag.Kind.CATEGORY, it)) }
            task.filled()?.let { add(Tag(Tag.Kind.TASK, it)) }
            people.forEach { add(Tag(Tag.Kind.PERSON, it)) }
        }

    val channelName: String
        get() = when (channel) {
            "slack" -> "Slack"
            "email" -> "Email"
            "teams" -> "Teams"
            else -> "Message"
        }

    /** The text in the editor before any local typing. */
    val text: String get() = final ?: draft
}

/** Tap a tag to see every draft that shares it. */
data class Tag(val kind: Kind, val value: String) {
    enum class Kind { CATEGORY, TASK, PERSON }

    val id: String get() = "$kind|${value.lowercase()}"

    fun matches(d: Draft): Boolean = d.tags.any { it.id == id }
}

/** Every draft to one person (or one group of people), shown as one row. */
data class PersonGroup(val id: String, val drafts: List<Draft>) {
    val name: String get() = drafts.firstOrNull()?.who ?: "Unknown"
    val stale: Boolean get() = drafts.any { it.pending && it.stale.filled() != null }
    val edited: Boolean get() = drafts.any { it.edited }
    val channels: String get() = drafts.map { it.channelName }.distinct().joinToString(" · ")
    val categories: List<String> get() = drafts.mapNotNull { it.category.filled() }.distinct()
}

/** One message in the Slack conversation Send would post to. */
data class ChatLine(val me: Boolean, val ts: Double, val text: String, val name: String? = null)

/** Messages in a row from one sender, under an hour apart: shown under one name and time. */
data class ChatRun(val me: Boolean, val name: String, val ts: Double, val lines: List<ChatLine>) {
    companion object {
        fun group(lines: List<ChatLine>, who: String): List<ChatRun> {
            val runs = mutableListOf<ChatRun>()
            for (l in lines) {
                val name = if (l.me) "You" else l.name.filled() ?: who
                val last = runs.lastOrNull()
                if (last != null && last.me == l.me && last.name == name && l.ts - last.lines.last().ts < 3600) {
                    runs[runs.size - 1] = last.copy(lines = last.lines + l)
                } else {
                    runs += ChatRun(l.me, name, l.ts, listOf(l))
                }
            }
            return runs
        }
    }
}

data class OutboxStats(
    val sent: Int = 0,
    val edited: Int = 0,
    val lessonsAt: Double? = null,
    /** When the Mac's message watcher last ran. Silence for 10 minutes shows red. */
    val watcherAt: Double? = null,
)

/** What the AI on the Mac is doing right now, and what it last answered, per draft. */
data class OutboxLive(
    val working: String? = null,
    val answers: Map<String, String> = emptyMap(),
    val problems: Map<String, String> = emptyMap(),
)

data class OutboxState(
    val items: List<Draft> = emptyList(),
    val stats: OutboxStats = OutboxStats(),
    val live: OutboxLive = OutboxLive(),
) {
    /** Drafts a newer message may have answered come first: drop them before anything else goes out. */
    val pending: List<Draft>
        get() = items.filter { it.pending }.let { p ->
            p.filter { it.stale.filled() != null } + p.filter { it.stale.filled() == null }
        }

    fun inTab(tab: OutboxTab): List<Draft> = when (tab) {
        OutboxTab.REVIEW -> pending
        OutboxTab.SENT -> items.filter { it.status == "sent" }
        OutboxTab.DROPPED -> items.filter { it.status == "dismissed" }
    }

    /** One row per person. To review: people with a may-not-be-needed draft first. */
    fun groups(tab: OutboxTab, tag: Tag?): List<PersonGroup> {
        val byKey = LinkedHashMap<String, MutableList<Draft>>()
        for (d in inTab(tab)) if (tag == null || tag.matches(d)) byKey.getOrPut(d.personKey) { mutableListOf() } += d
        val groups = byKey.map { PersonGroup(it.key, it.value) }
        return if (tab == OutboxTab.REVIEW) groups.filter { it.stale } + groups.filter { !it.stale } else groups
    }

    /** Categories in this tab, most drafts first. */
    fun categories(tab: OutboxTab): List<Pair<String, Int>> =
        inTab(tab).mapNotNull { it.category.filled() }.groupingBy { it }.eachCount().toList()
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })

    companion object {
        fun parse(text: String): OutboxState {
            val root = JSONObject(text)
            val stats = root.optJSONObject("stats")
            val live = root.optJSONObject("live")
            return OutboxState(
                items = root.optJSONArray("items").objects().mapNotNull(::draft),
                stats = OutboxStats(
                    sent = stats?.optInt("sent") ?: 0,
                    edited = stats?.optInt("edited") ?: 0,
                    lessonsAt = stats?.number("lessons_at"),
                    watcherAt = stats?.number("watcher_at"),
                ),
                live = OutboxLive(
                    working = live?.string("working"),
                    answers = live?.optJSONObject("answers").strings(),
                    problems = live?.optJSONObject("problems").strings(),
                ),
            )
        }

        fun draft(o: JSONObject): Draft? {
            val id = o.string("id") ?: return null
            return Draft(
                id = id,
                created = o.number("created"),
                updated = o.number("updated"),
                origin = o.string("origin"),
                channel = o.string("channel"),
                toName = o.string("to_name"),
                about = o.string("about"),
                theirMessage = o.string("their_message"),
                note = o.string("note"),
                draft = o.string("draft").orEmpty(),
                final = o.string("final"),
                status = o.string("status") ?: "pending",
                sentAt = o.number("sent_at"),
                file = o.string("file"),
                error = o.string("error"),
                edited = o.optBoolean("edited"),
                canSend = o.optBoolean("can_send"),
                stale = o.string("stale"),
                threadTs = o.string("thread_ts"),
                task = o.string("task"),
                category = o.string("category"),
                people = o.optJSONArray("people").texts(),
                told = o.optJSONArray("told").texts(),
            )
        }

        fun chat(text: String): List<ChatLine> =
            JSONObject(text).optJSONArray("messages").objects().mapNotNull { m ->
                val body = m.string("text") ?: return@mapNotNull null
                ChatLine(m.optBoolean("me"), m.number("ts") ?: 0.0, body, m.string("name"))
            }
    }
}

enum class OutboxTab(val title: String) { REVIEW("To review"), SENT("Sent"), DROPPED("Dropped") }

/** "5m", "3h", "2d" since [ts] (seconds since 1970). */
fun ago(ts: Double?, nowMs: Long = System.currentTimeMillis()): String {
    if (ts == null) return ""
    val s = (nowMs / 1000.0 - ts).coerceAtLeast(0.0)
    return when {
        s < 3600 -> "${(s / 60).toInt().coerceAtLeast(1)}m"
        s < 86400 -> "${(s / 3600).toInt()}h"
        else -> "${(s / 86400).toInt()}d"
    }
}

/** How the AI's redo or check on a draft ended, read from the first state after `live.working` moved off it. */
sealed interface WorkEnd {
    data class Problem(val text: String) : WorkEnd
    data class Answer(val text: String) : WorkEnd
    data object Redone : WorkEnd
}

/** [watching] is the draft the AI was working on at the last look; null while it still is, or was on nothing. */
fun workEnded(watching: String?, live: OutboxLive): WorkEnd? {
    if (watching == null || live.working == watching) return null
    live.problems[watching].filled()?.let { return WorkEnd.Problem(it) }
    live.answers[watching].filled()?.let { return WorkEnd.Answer(it) }
    return WorkEnd.Redone
}

/**
 * The text Send may go out with: the Mac's saved `final`, only when it is exactly the editor text
 * (trimmed, as the Mac stores it). Null means don't send.
 */
fun savedForSend(saved: Draft?, editor: String): String? {
    val final = saved?.final ?: return null
    return final.takeIf { it.isNotEmpty() && it == editor.trim() }
}

/** The second line of a person's row. */
val PersonGroup.subtitle: String
    get() {
        if (drafts.size == 1) {
            val d = drafts.first()
            val state = when (d.status) {
                "dismissed" -> " · dropped"
                "sent" -> " · sent"
                else -> ""
            }
            return d.channelName + state + (d.about.filled()?.let { " · $it" } ?: "")
        }
        return "$channels · " + drafts.mapNotNull { it.about.filled() }.joinToString("; ")
    }

/** When the row last changed: drafted (To review) or finished (Sent, Dropped). */
fun PersonGroup.latest(tab: OutboxTab): Double? =
    drafts.mapNotNull { if (tab == OutboxTab.REVIEW) it.created else it.updated }.maxOrNull()

/** "drafted 3h ago · sent 1h ago · from the unsent list · notes.md". */
fun Draft.meta(nowMs: Long = System.currentTimeMillis()): String = buildList {
    created?.let { add("drafted ${ago(it, nowMs)} ago") }
    if (status == "sent") (sentAt ?: updated)?.let { add("sent ${ago(it, nowMs)} ago") }
    if (status == "dismissed") updated?.let { add("dropped ${ago(it, nowMs)} ago") }
    if (origin == "seed") add("from the unsent list")
    file.filled()?.let { add(it.trimEnd('/').substringAfterLast('/')) }
}.joinToString(" · ")

/** "12 sent · 5 edited · lessons 3h ago". */
fun OutboxStats.line(nowMs: Long = System.currentTimeMillis()): String =
    "$sent sent · $edited edited" + (lessonsAt?.let { " · lessons ${ago(it, nowMs)} ago" } ?: "")

/** Silence must never look like "nothing changed": no watcher run for 10 minutes is shown as a problem. */
fun OutboxStats.watcherDown(nowMs: Long = System.currentTimeMillis()): Boolean =
    watcherAt == null || nowMs / 1000.0 - watcherAt > 600

fun OutboxStats.watcherLine(nowMs: Long = System.currentTimeMillis()): String =
    if (watcherAt == null) "Message watcher stopped: drafts and tasks aren't being kept current"
    else "Message watcher stopped ${ago(watcherAt, nowMs)} ago: drafts and tasks aren't being kept current"

/** A message over 600 characters or 9 lines opens in place instead of filling the screen. */
fun chatIsLong(text: String): Boolean = text.length > 600 || text.split('\n').size > 9

internal fun String?.filled(): String? = this?.takeIf { it.isNotBlank() }

/** Same text apart from spacing: an untouched draft isn't "your version". */
internal fun sameText(a: String?, b: String?): Boolean = a.orEmpty().trim() == b.orEmpty().trim()

private fun JSONObject.string(key: String): String? = if (isNull(key)) null else optString(key)

private fun JSONObject.number(key: String): Double? = if (isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }

private fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this!!.optJSONObject(it) }

private fun JSONArray?.texts(): List<String> =
    (0 until (this?.length() ?: 0)).mapNotNull { i -> this!!.optString(i).takeIf { !isNull(i) && it.isNotEmpty() } }

private fun JSONObject?.strings(): Map<String, String> =
    this?.keys()?.asSequence()?.mapNotNull { k -> string(k)?.let { k to it } }?.toMap().orEmpty()
