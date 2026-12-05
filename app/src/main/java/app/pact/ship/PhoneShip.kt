package app.pact.ship

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import app.pact.BuildConfig
import app.pact.PactApp
import app.pact.util.hasUsageAccess
import app.pact.util.startOfDayMs
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Posts today's foreground time to the screen-time host.
 * The cable is not involved. ActivityWatch on the phone stays local.
 * Host, device id, and hostname come from pact.local.json at build time.
 */
class PhoneShip(private val context: Context) {
    fun uploadToday() {
        if (UPLOAD_URL.isBlank()) return
        val token = readToken() ?: return
        if (!hasUsageAccess(context)) {
            Log.i(TAG, "usage access is off, so nothing was uploaded")
            return
        }
        val now = System.currentTimeMillis()
        val today = startOfDayMs(now)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastDay = prefs.getLong(KEY_LAST_DAY, today)
        // Close out the day the last upload was for, so its final minutes are not lost.
        if (lastDay < today) upload(token, lastDay, today)
        upload(token, today, now)
        prefs.edit().putLong(KEY_LAST_DAY, today).apply()
    }

    private fun upload(token: String, fromMs: Long, untilMs: Long) {
        val app = context.applicationContext as PactApp
        val spans = app.usage.foregroundSpans(fromMs, untilMs)
        val labels = HashMap<String, String>()
        val packages = context.packageManager
        for (span in spans) {
            if (span.packageName !in labels) {
                labels[span.packageName] = applicationLabel(packages, span.packageName)
            }
        }
        val report = buildReport(
            deviceId = deviceId(),
            deviceName = deviceName(),
            hostname = hostname(),
            tz = ZoneId.systemDefault(),
            now = Instant.ofEpochMilli(untilMs - 1),
            spans = spans,
            labels = labels,
        )
        val body = report.toString().toByteArray(Charsets.UTF_8)
        val code = post(token, body)
        Log.i(
            TAG,
            "shipped ${report.getString("day")} ${report.get("screen_seconds")}s http $code",
        )
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (code in 200..299) prefs.putLong("last_ok", System.currentTimeMillis()) else prefs.putInt("last_code", code)
        prefs.apply()
    }

    private fun readToken(): String? {
        val file = File(context.filesDir, "ship/token")
        if (!file.isFile) {
            if (!missingTokenLogged) {
                missingTokenLogged = true
                Log.i(TAG, "no upload token in ${file.path}")
            }
            return null
        }
        val token = file.readText().trim()
        if (token.length < 16) return null
        return token
    }

    private fun deviceId(): String {
        val configured = BuildConfig.SHIP_DEVICE_ID.trim()
        if (configured.isNotEmpty()) return configured
        val file = File(context.filesDir, "ship/device-id")
        if (file.isFile) {
            val saved = file.readText().trim()
            if (saved.length >= 8) return saved
        }
        val created = UUID.randomUUID().toString()
        file.parentFile?.mkdirs()
        file.writeText(created + "\n")
        return created
    }

    private fun hostname(): String {
        val configured = BuildConfig.SHIP_HOSTNAME.trim()
        if (configured.isNotEmpty()) return configured
        val raw = Build.DEVICE.trim().ifBlank { "phone" }
        val cleaned = raw.lowercase().replace(Regex("[^a-z0-9._-]"), "-").trim('-').take(40)
        return cleaned.ifBlank { "phone" }
    }

    private fun deviceName(): String {
        val stored = Settings.Global.getString(context.contentResolver, "device_name")?.trim().orEmpty()
        if (stored.isNotEmpty()) return stored
        val model = Build.MODEL?.trim().orEmpty()
        if (model.isNotEmpty() && !model.equals("Android", ignoreCase = true)) return model
        return "Phone"
    }

    private fun applicationLabel(packages: PackageManager, packageName: String): String {
        return runCatching {
            packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName.substringAfterLast('.'))
    }

    private fun post(token: String, body: ByteArray): Int {
        val conn = (URL(UPLOAD_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            requestMethod = "POST"
            doOutput = true
            setFixedLengthStreamingMode(body.size)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                throw IOException("upload http $code ${text.take(160)}")
            }
            return code
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TAG = "PactShip"
        private const val UPLOAD_URL = BuildConfig.SHIP_UPLOAD_URL
        private const val PREFS = "pact_ship"
        private const val KEY_LAST_DAY = "last_day"

        @Volatile
        private var missingTokenLogged = false
    }
}
