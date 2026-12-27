package app.pact.life

import android.content.Context
import android.util.Log
import app.pact.BuildConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** The small documents kept on the server Pact already uploads to: same host, same token. */
internal object LifeServer {
    private const val TAG = "PactLife"

    /** Empty when no server is set for this build. */
    fun url(name: String): String = BuildConfig.SHIP_UPLOAD_URL.trim().let { url ->
        if (url.isBlank()) "" else url.substringBeforeLast("/activity").trimEnd('/') + "/life/$name"
    }

    fun token(context: Context): String? =
        File(context.filesDir, "ship/token").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.length >= 16 }

    /** The status and the body, or null when the server wasn't reached. Off the main thread. */
    fun call(method: String, url: String, token: String, body: String? = null): Pair<Int, String>? {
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
