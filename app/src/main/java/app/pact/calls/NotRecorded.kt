package app.pact.calls

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * People and WhatsApp groups whose calls are not recorded. Kept in Pact's private files, never in
 * a log. Someone counts from the moment they are added: older recordings stay until deleted.
 */
object NotRecorded {
    data class Entry(val name: String, val numbers: List<String> = emptyList(), val since: Long = 0)

    private fun prefs(context: Context) = context.getSharedPreferences("pact_calls_not_recorded", Context.MODE_PRIVATE)

    @Synchronized
    fun all(context: Context): List<Entry> = parse(prefs(context).getString("people", null).orEmpty())

    /** Adding someone again adds their number and keeps when they were first added. */
    @Synchronized
    fun add(context: Context, name: String, numbers: List<String> = emptyList()) {
        val clean = name.trim().ifEmpty { numbers.firstOrNull() ?: return }
        val now = all(context)
        val old = now.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        val entry = Entry(clean, (old?.numbers.orEmpty() + numbers).distinct(), old?.since ?: System.currentTimeMillis())
        save(context, now.filter { it != old } + entry)
    }

    @Synchronized
    fun remove(context: Context, entry: Entry) = save(context, all(context).filter { it.name != entry.name })

    private fun save(context: Context, people: List<Entry>) {
        prefs(context).edit().putString("people", write(people.sortedBy { it.name.lowercase() })).commit()
    }

    internal fun write(people: List<Entry>): String = JSONArray(
        people.map { JSONObject().put("name", it.name).put("numbers", JSONArray(it.numbers)).put("since", it.since) },
    ).toString()

    internal fun parse(text: String): List<Entry> = runCatching {
        val list = JSONArray(text)
        List(list.length()) { i ->
            val o = list.getJSONObject(i)
            val numbers = o.optJSONArray("numbers") ?: JSONArray()
            Entry(o.getString("name"), List(numbers.length()) { numbers.getString(it) }, o.optLong("since"))
        }
    }.getOrDefault(emptyList())

    /** Whether a call that started at [startMs] is with someone on the list. [names] is everything known about who. */
    fun covers(context: Context, startMs: Long, names: List<String>, number: String = ""): Boolean =
        covers(all(context), startMs, names, number)

    internal fun covers(people: List<Entry>, startMs: Long, names: List<String>, number: String): Boolean {
        // The stamp a call is known by has no milliseconds.
        val then = people.filter { it.since / 1_000 <= startMs / 1_000 }
        if (then.isEmpty()) return false
        val whole = (names.flatMap { listOf(it) + Caller.listed(it) }).flatMap { CallBook.keys(it, it) } + CallBook.keys("", number)
        return then.any { entry -> (CallBook.keys(entry.name, "") + entry.numbers.flatMap { CallBook.keys("", it) }).any { it in whole } }
    }
}
