package app.pact.ship

import android.content.Context
import android.util.Log
import app.pact.BuildConfig
import app.pact.widget.MacWidget
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import org.json.JSONObject

/** "charging", "plugged" (power connected, not charging) or "battery". */
data class MacBattery(
    val percent: Int,
    val state: String,
    /** To empty on battery, to full while charging. */
    val minutes: Int?,
    val health: Int?,
    val cycles: Int?,
    val lowPower: Boolean,
)

/** "wifi", "hotspot", "wired" or "none". */
data class MacNetwork(val online: Boolean, val kind: String, val name: String?, val rssi: Int?)

data class MacMemory(val used: Long, val total: Long, val pressure: String)

data class MacCpu(val percent: Int, val temp: Int?)

data class MacGpu(val temp: Int)

data class MacDisk(val free: Long, val total: Long)

/** What the Mac last sent: each part is null when the Mac could not read it. */
data class MacReport(
    val name: String?,
    val publishedAtMs: Long?,
    /** The last send was the Mac going to sleep. */
    val sleeping: Boolean,
    val battery: MacBattery?,
    val network: MacNetwork?,
    val memory: MacMemory?,
    val cpu: MacCpu?,
    val gpu: MacGpu?,
    val disk: MacDisk?,
    val fetchedAtMs: Long,
)

/**
 * Reads GET /mac from the receiver: the Mac's battery, internet, memory, CPU and disk, sent
 * there by the menu bar app. Same host and token as /claude. Cached, so the widget shows the
 * last reading offline (marked old by its time, never shown as current).
 */
object MacStatus {
    private const val TAG = "PactMac"
    private const val PREFS = "pact_mac"
    private const val KEY_JSON = "mac"
    private const val KEY_AT = "fetched_at"

    private val macUrl: String
        get() = BuildConfig.SHIP_UPLOAD_URL.trim().let { url ->
            if (url.isBlank()) "" else url.substringBeforeLast("/activity").trimEnd('/') + "/mac"
        }

    /** Network call: run off the main thread. Redraws the widget either way, since staleness moves with the clock. */
    fun refresh(context: Context): Boolean {
        val fresh = fetch(context)
        MacWidget.updateAll(context)
        app.pact.widget.PactWidget.updateAll(context)
        return fresh
    }

    private fun fetch(context: Context): Boolean {
        val url = macUrl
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
                Log.i(TAG, "mac http ${conn.responseCode}")
                return false
            }
            conn.inputStream.bufferedReader().readText()
        } catch (e: Exception) {
            Log.i(TAG, "mac failed: ${e.message}")
            return false
        } finally {
            conn.disconnect()
        }
        val report = runCatching { parse(text, 0L) }.getOrNull() ?: return false
        store(context, text)
        Log.i(TAG, "mac ok: published ${report.publishedAtMs}")
        return true
    }

    /** Keeps a document that came another way (the remote's answer straight from the Mac), unless it is older than the one kept. */
    fun store(context: Context, text: String) {
        val incoming = runCatching { parse(text, 0L) }.getOrNull()?.publishedAtMs ?: return
        val kept = cached(context)?.publishedAtMs
        if (kept != null && kept > incoming) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_JSON, text)
            .putLong(KEY_AT, System.currentTimeMillis())
            .apply()
    }

    fun cached(context: Context): MacReport? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val text = prefs.getString(KEY_JSON, null) ?: return null
        return runCatching { parse(text, prefs.getLong(KEY_AT, 0L)) }.getOrNull()
    }

    fun parse(text: String, fetchedAtMs: Long): MacReport {
        val root = JSONObject(text)
        val battery = root.optJSONObject("battery")?.let { b ->
            val percent = int(b, "percent") ?: return@let null
            MacBattery(
                percent = percent,
                state = text(b, "state") ?: "battery",
                minutes = int(b, "minutes")?.takeIf { it > 0 },
                health = int(b, "health"),
                cycles = int(b, "cycles"),
                lowPower = b.optBoolean("low_power"),
            )
        }
        val network = root.optJSONObject("network")?.let { n ->
            MacNetwork(n.optBoolean("online"), text(n, "kind") ?: "none", text(n, "name"), int(n, "rssi"))
        }
        val memory = root.optJSONObject("memory")?.let { m ->
            val used = long(m, "used") ?: return@let null
            val total = long(m, "total")?.takeIf { it > 0 } ?: return@let null
            MacMemory(used, total, text(m, "pressure") ?: "normal")
        }
        val cpu = root.optJSONObject("cpu")?.let { c -> int(c, "percent")?.let { MacCpu(it, int(c, "temp")) } }
        val disk = root.optJSONObject("disk")?.let { d ->
            val free = long(d, "free") ?: return@let null
            MacDisk(free, long(d, "total") ?: 0L)
        }
        return MacReport(
            name = text(root, "name"),
            publishedAtMs = text(root, "published_at")?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() },
            sleeping = root.optBoolean("sleeping"),
            battery = battery,
            network = network,
            memory = memory,
            cpu = cpu,
            gpu = root.optJSONObject("gpu")?.let { g -> int(g, "temp")?.let { MacGpu(it) } },
            disk = disk,
            fetchedAtMs = fetchedAtMs,
        )
    }

    private fun text(row: JSONObject, key: String): String? =
        if (row.isNull(key)) null else row.optString(key).trim().takeIf { it.isNotEmpty() }

    private fun long(row: JSONObject, key: String): Long? =
        if (row.isNull(key) || !row.has(key)) null else row.optDouble(key).takeIf { !it.isNaN() }?.toLong()

    private fun int(row: JSONObject, key: String): Int? = long(row, key)?.toInt()
}
