package app.pact.calls

import android.content.Context
import app.pact.BuildConfig
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The folder a call goes in on the Mac. */
enum class CallCategory(val label: String) { FAMILY("Family"), FRIENDS("Friends"), WORK("Work"), OTHER("Other") }

/**
 * What is known about each recording, and which category each person is in. Kept in Pact's
 * private files, one small file a call, named by when it started. No names go in the log.
 */
object CallBook {
    data class Call(
        val stamp: String,
        val app: String = "",
        val who: String = "",
        val number: String = "",
        val category: String = "",
        val mic: String = "",
        /** The Mac has the audio, and the details as they are now. */
        val sent: Boolean = false,
        val told: Boolean = false,
        /** The name of a file that was never finished, so there is nothing to copy. */
        val skip: String = "",
        /** Family, Friends or Work was asked on a notification. */
        val asked: Boolean = false,
        /** The phone's call log was asked again, once. */
        val lookedUp: Boolean = false,
        /** Your own words about it. */
        val comment: String = "",
        val group: Boolean = false,
    )

    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss")
    private val WORK_APPS = listOf("teams", "slack", "meet", "zoom", "webex")

    fun stamp(at: LocalDateTime): String = at.format(STAMP)
    fun startMs(stamp: String): Long = LocalDateTime.parse(stamp, STAMP).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** "2026-12-25-10-24-37-WhatsApp" starts with its stamp. */
    fun stampOf(fileName: String): String? = fileName.take(19).takeIf { it.length == 19 && runCatching { startMs(it) }.isSuccess }

    private fun folder(context: Context) = File(context.filesDir, "calls/book").apply { mkdirs() }

    @Synchronized
    fun get(context: Context, stamp: String): Call {
        val o = runCatching { JSONObject(File(folder(context), "$stamp.json").readText()) }.getOrNull() ?: return Call(stamp)
        return Call(
            stamp, o.optString("app"), o.optString("who"), o.optString("number"), o.optString("category"), o.optString("mic"),
            o.optBoolean("sent"), o.optBoolean("told"), o.optString("unfinished"), o.optBoolean("asked"), o.optBoolean("lookedUp"),
            o.optString("comment"), o.optBoolean("group"),
        )
    }

    @Synchronized
    fun update(context: Context, stamp: String, change: (Call) -> Call): Call {
        val call = change(get(context, stamp))
        val o = JSONObject().put("app", call.app).put("who", call.who).put("number", call.number).put("category", call.category)
            .put("mic", call.mic).put("sent", call.sent).put("told", call.told).put("unfinished", call.skip).put("asked", call.asked).put("lookedUp", call.lookedUp)
            .put("comment", call.comment).put("group", call.group)
        val file = File(folder(context), "$stamp.json")
        val part = File(file.path + ".part")
        part.writeText(o.toString())
        part.renameTo(file)
        return call
    }

    fun exists(context: Context, stamp: String) = File(folder(context), "$stamp.json").exists()

    @Synchronized
    fun remove(context: Context, stamp: String) {
        File(folder(context), "$stamp.json").delete()
    }

    /**
     * A WhatsApp call Pact can't place: a group, whose members the phone isn't told, or no name at
     * all. It could include someone on the don't-record list, so it isn't copied until it is sorted.
     */
    internal fun held(call: Call): Boolean = !call.sent && call.category.isEmpty() && (call.group || call.who.isEmpty()) &&
        call.app.isNotEmpty() && call.app != "Phone" && WORK_APPS.none { call.app.contains(it, ignoreCase = true) }

    fun all(context: Context): List<Call> =
        folder(context).list().orEmpty().filter { it.endsWith(".json") }.map { get(context, it.removeSuffix(".json")) }.sortedByDescending { it.stamp }

    // Who is who

    private fun people(context: Context) = context.getSharedPreferences("pact_call_people", Context.MODE_PRIVATE)

    /** A person is their number and their name, so "Papa" on WhatsApp is the "Papa" who phones. */
    internal fun keys(who: String, number: String): List<String> = listOfNotNull(
        number.filter { it.isDigit() }.takeLast(10).takeIf { it.length >= 7 }?.let { "t:$it" },
        who.trim().lowercase().takeIf { it.isNotEmpty() }?.let { "n:$it" },
    )

    /** Work for a work app, else what was chosen for this person, else Work for someone from work or a group with one in it, else "". */
    fun categoryOf(context: Context, app: String, who: String, number: String): String {
        if (WORK_APPS.any { app.contains(it, ignoreCase = true) }) return CallCategory.WORK.label
        val saved = people(context)
        return sorted(who, number, BuildConfig.WORK_NAME_WORD) { saved.getString(it, null) }
    }

    /**
     * [saved] is what was chosen for a key, and comes first. Contacts from work can have [word] in their
     * name ("Priya ACME"), unless they left ("Priya EX ACME"). Family in a group decides nothing.
     */
    internal fun sorted(who: String, number: String, word: String, saved: (String) -> String?): String {
        keys(who, number).firstNotNullOfOrNull(saved)?.let { return it }
        val work = CallCategory.WORK.label
        fun named(one: String) = one.split(Regex("\\s+")).let { words -> word.isNotEmpty() && word in words && words.none { it.equals("ex", ignoreCase = true) } }
        return if (Caller.listed(who).any { one -> keys(one, one).firstNotNullOfOrNull(saved)?.let { it == work } ?: named(one) }) work else ""
    }

    /** Remembers the person, and puts their calls that had no category in this one. */
    fun choose(context: Context, stamp: String, category: CallCategory) {
        val call = get(context, stamp)
        val keys = keys(call.who, call.number)
        people(context).edit().apply { keys.forEach { putString(it, category.label) } }.apply()
        for (other in all(context)) {
            val same = other.stamp == stamp || keys(other.who, other.number).any { it in keys }
            if (same && other.category.isEmpty()) update(context, other.stamp) { it.copy(category = category.label, told = false) }
        }
    }
}
