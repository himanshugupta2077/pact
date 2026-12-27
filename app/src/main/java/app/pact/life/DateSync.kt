package app.pact.life

import android.content.Context
import android.util.Log
import app.pact.BuildConfig
import app.pact.PactApp
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Keeps a copy of the important dates on the server Pact already uploads to (same host, same
 * token), so an uninstall or a lost phone doesn't take them along. Three steps, in this order:
 *
 * 1. Once after an install: take back what the server kept. Nothing is sent before this has
 *    worked, so a fresh, empty install can never replace a good copy.
 * 2. Take in dates the Mac left in the inbox (an import), then empty the inbox.
 * 3. Send the dates if they changed.
 */
object DateSync {
    private const val TAG = "PactDates"
    private const val PREFS = "pact_dates"
    private const val DATES = "dates"
    private const val INBOX = "dates-inbox"

    /**
     * Guards the counters only. [changed] is called on the main thread as a date is saved, so it must
     * never wait for [run], which holds its own lock across network calls.
     */
    private val counters = Any()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun url(name: String): String = BuildConfig.SHIP_UPLOAD_URL.trim().let { url ->
        if (url.isBlank()) "" else url.substringBeforeLast("/activity").trimEnd('/') + "/life/$name"
    }

    /** A change was made on the phone; the next [run] sends it. */
    fun changed(context: Context) {
        val p = prefs(context)
        synchronized(counters) {
            val e = p.edit().putInt("changes", p.getInt("changes", 0) + 1)
            if (p.getLong("unsent_since", 0L) == 0L) e.putLong("unsent_since", System.currentTimeMillis())
            e.apply()
        }
    }

    /** Since when changes have been waiting to be copied to the server; 0 when all are there. */
    fun unsentSince(context: Context): Long = prefs(context).getLong("unsent_since", 0L)

    /** Network calls: run off the main thread. True when the server has everything. */
    @Synchronized
    fun run(app: PactApp): Boolean {
        if (url(DATES).isBlank()) return false
        val token = File(app.filesDir, "ship/token").takeIf { it.isFile }?.readText()?.trim()
        if (token == null || token.length < 16) return false
        val p = prefs(app)

        if (!p.getBoolean("adopted", false)) {
            val (code, body) = call("GET", url(DATES), token) ?: return false
            when (code) {
                200 -> {
                    val kept = Dates.parse(body) ?: return false
                    val back = app.dates.adopt(kept)
                    if (back > 0) Log.i(TAG, "took back $back dates from the server")
                    // The phone may hold dates the server never saw.
                    if (app.dates.dates.value.size > kept.size) changed(app)
                }
                404 -> if (app.dates.dates.value.isNotEmpty()) changed(app)
                else -> return false
            }
            p.edit().putBoolean("adopted", true).apply()
        }

        call("GET", url(INBOX), token)?.let { (code, body) ->
            val left = if (code == 200) Dates.parse(body).orEmpty() else emptyList()
            if (left.isNotEmpty()) {
                val taken = app.dates.merge(left)
                Log.i(TAG, "took $taken of ${left.size} dates from the inbox")
                call("POST", url(INBOX), token, "[]")
            }
        }

        val changes = p.getInt("changes", 0)
        if (changes == p.getInt("sent", 0)) return true
        val (code, _) = call("POST", url(DATES), token, Dates.write(app.dates.dates.value)) ?: return false
        if (code !in 200..299) {
            Log.i(TAG, "dates not copied: http $code")
            return false
        }
        synchronized(counters) {
            val e = p.edit().putInt("sent", changes)
            if (p.getInt("changes", 0) == changes) e.putLong("unsent_since", 0L)
            e.apply()
        }
        return true
    }

    /** The status and the body, or null when the server wasn't reached. */
    private fun call(method: String, url: String, token: String, body: String? = null): Pair<Int, String>? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            if (body != null) {
                val bytes = body.toByteArray()
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } catch (e: Exception) {
            Log.i(TAG, "server not reached: ${e.message}")
            null
        } finally {
            conn.disconnect()
        }
    }
}
