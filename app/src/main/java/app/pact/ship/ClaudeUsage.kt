package app.pact.ship

import android.content.Context
import android.util.Log
import app.pact.BuildConfig
import app.pact.widget.ClaudeWidget
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import org.json.JSONObject

/** One Claude limit: percent used, and when it starts again. */
data class ClaudeWindow(val percent: Int, val resetsAtMs: Long?) {
    /** A window whose reset time has passed starts again from zero, before the next reading arrives. */
    fun current(nowMs: Long): ClaudeWindow =
        if (resetsAtMs != null && resetsAtMs <= nowMs) ClaudeWindow(0, null) else this
}

/** One Claude Code login (Work or Personal) as the Mac last read it. */
data class ClaudeAccount(
    val name: String,
    val label: String,
    val readAtMs: Long?,
    val session: ClaudeWindow?,
    val week: ClaudeWindow?,
    val fable: ClaudeWindow?,
    val creditsUsed: Double? = null,
    val creditsLimit: Double? = null,
    /** Shown instead of the limits when there is no reading. */
    val message: String? = null,
    /** A warning such as "Login idle. Run clw to update." */
    val note: String? = null,
) {
    fun current(nowMs: Long): ClaudeAccount = copy(
        session = session?.current(nowMs),
        week = week?.current(nowMs),
        fable = fable?.current(nowMs),
    )
}

data class ClaudeReport(val publishedAtMs: Long?, val accounts: List<ClaudeAccount>, val fetchedAtMs: Long)

/**
 * Reads GET /claude from the receiver: the Mac's Claude usage for each account, sent there
 * by the menu bar app. Same host and token as /summary. Cached, so the widget shows the
 * last reading offline.
 */
object ClaudeUsage {
    private const val TAG = "PactClaude"
    private const val PREFS = "pact_claude"
    private const val KEY_JSON = "claude"
    private const val KEY_AT = "fetched_at"

    private val claudeUrl: String
        get() = BuildConfig.SHIP_UPLOAD_URL.trim().let { url ->
            if (url.isBlank()) "" else url.substringBeforeLast("/activity").trimEnd('/') + "/claude"
        }

    /** Network call: run off the main thread. Redraws the widget either way, since the now line moves. */
    fun refresh(context: Context): Boolean {
        val fresh = fetch(context)
        ClaudeWidget.updateAll(context)
        return fresh
    }

    private fun fetch(context: Context): Boolean {
        val url = claudeUrl
        if (url.isBlank()) return false
        val token = File(context.filesDir, "ship/token").takeIf { it.isFile }?.readText()?.trim()
        if (token == null || token.length < 16) return false
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        val text = try {
            if (conn.responseCode !in 200..299) {
                Log.i(TAG, "claude http ${conn.responseCode}")
                return false
            }
            conn.inputStream.bufferedReader().readText()
        } catch (e: Exception) {
            Log.i(TAG, "claude failed: ${e.message}")
            return false
        } finally {
            conn.disconnect()
        }
        val report = runCatching { parse(text, 0L) }.getOrNull() ?: return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_JSON, text)
            .putLong(KEY_AT, System.currentTimeMillis())
            .apply()
        Log.i(TAG, "claude ok: ${report.accounts.size} accounts")
        return true
    }

    fun cached(context: Context): ClaudeReport? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val text = prefs.getString(KEY_JSON, null) ?: return null
        return runCatching { parse(text, prefs.getLong(KEY_AT, 0L)) }.getOrNull()
    }

    fun parse(text: String, fetchedAtMs: Long): ClaudeReport {
        val root = JSONObject(text)
        val array = root.optJSONArray("accounts")
        val accounts = (0 until (array?.length() ?: 0)).map { i ->
            val row = array!!.getJSONObject(i)
            ClaudeAccount(
                name = row.optString("name"),
                label = text(row, "label") ?: text(row, "name") ?: "Claude",
                readAtMs = time(row, "read_at"),
                session = window(row, "session"),
                week = window(row, "week"),
                fable = window(row, "fable"),
                creditsUsed = number(row, "credits_used"),
                creditsLimit = number(row, "credits_limit"),
                message = text(row, "message"),
                note = text(row, "note"),
            )
        }
        return ClaudeReport(time(root, "published_at"), accounts, fetchedAtMs)
    }

    private fun window(row: JSONObject, key: String): ClaudeWindow? {
        val w = row.optJSONObject(key) ?: return null
        val percent = number(w, "percent") ?: return null
        return ClaudeWindow(Math.round(percent).toInt(), time(w, "resets_at"))
    }

    private fun text(row: JSONObject, key: String): String? =
        if (row.isNull(key)) null else row.optString(key).trim().takeIf { it.isNotEmpty() }

    private fun number(row: JSONObject, key: String): Double? =
        if (row.isNull(key)) null else row.optDouble(key).takeIf { !it.isNaN() }

    private fun time(row: JSONObject, key: String): Long? =
        text(row, key)?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
}
