package app.pact.outbox

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.pact.BuildConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Why the phone can't talk to the Mac's Outbox. Each shows as one plain line. */
class OutboxProblem(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { NOT_SET_UP, NO_TOKEN, NO_VPN, UNREACHABLE, REFUSED, FORBIDDEN, LOCKED, OTHER }
}

/** An answer from the Mac: http status and the JSON body (empty object when there was none). */
data class HubReply(val code: Int, val json: JSONObject) {
    val ok: Boolean get() = code in 200..299
    val error: String get() = json.optString("error").ifBlank { "the Mac answered http $code" }
}

/**
 * Talks to Hub on the Mac over Tailscale. Address from pact.local.json (hubUrl), token in
 * files/hub/token. Requests only go out over the VPN, and nothing here is written to disk
 * except the pending count for the home row.
 */
object OutboxClient {
    const val MODULE = "outbox"
    private const val PREFS = "pact_outbox"

    /** One request at a time, so a slow poll can't land after an action and undo what it showed. */
    private val lock = Mutex()

    fun configured(): Boolean = BuildConfig.HUB_URL.isNotBlank()

    fun token(context: Context): String? {
        val file = File(context.filesDir, "hub/token")
        val token = runCatching { file.readText().trim() }.getOrNull() ?: return null
        return token.takeIf { it.length >= 16 }
    }

    suspend fun state(context: Context): OutboxState {
        val json = expectOk(call(context, "GET", "/outbox/state")).json
        // A 200 without items is not an empty Outbox: say so instead of showing "Nothing to review".
        if (!json.has("items")) throw OutboxProblem(OutboxProblem.Kind.OTHER, "The Mac's answer couldn't be read.")
        return OutboxState.parse(json.toString())
    }

    suspend fun preview(context: Context, id: String): List<ChatLine> =
        OutboxState.chat(expectOk(call(context, "GET", "/outbox/preview?id=" + URLEncoder.encode(id, "UTF-8"))).json.toString())

    /** POST /outbox/act. 4xx answers other than the token ones come back as a [HubReply], not an exception. */
    suspend fun act(context: Context, body: JSONObject): HubReply = call(context, "POST", "/outbox/act", body)

    private fun expectOk(r: HubReply): HubReply {
        if (!r.ok) throw OutboxProblem(OutboxProblem.Kind.OTHER, r.error)
        return r
    }

    suspend fun call(context: Context, method: String, path: String, body: JSONObject? = null): HubReply =
        withContext(Dispatchers.IO) {
            if (!configured()) throw problem(OutboxProblem.Kind.NOT_SET_UP)
            val token = token(context) ?: throw problem(OutboxProblem.Kind.NO_TOKEN)
            lock.withLock {
                // Bound to the VPN network: a 100.x address must never be reached over a carrier.
                val cm = context.getSystemService(ConnectivityManager::class.java)
                val network = cm?.activeNetwork
                val vpn = network != null && cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                if (!vpn) throw problem(OutboxProblem.Kind.NO_VPN)
                val conn = runCatching { network!!.openConnection(URL(BuildConfig.HUB_URL + path)) as HttpURLConnection }
                    .getOrElse { throw problem(OutboxProblem.Kind.UNREACHABLE) }
                try {
                    conn.connectTimeout = 5_000
                    conn.readTimeout = 15_000
                    conn.requestMethod = method
                    conn.useCaches = false
                    conn.setRequestProperty("Authorization", "Bearer $token")
                    conn.setRequestProperty("Accept", "application/json")
                    val bytes = body?.toString()?.toByteArray(Charsets.UTF_8)
                    if (bytes != null) {
                        conn.doOutput = true
                        conn.setFixedLengthStreamingMode(bytes.size)
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        conn.outputStream.use { it.write(bytes) }
                    }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    tokenProblem(code)?.let { throw problem(it) }
                    HubReply(code, parseJson(text))
                } catch (e: OutboxProblem) {
                    throw e
                } catch (e: Exception) {
                    throw problem(OutboxProblem.Kind.UNREACHABLE)
                } finally {
                    conn.disconnect()
                }
            }
        }

    /** For the home row: the last count read, and when (0 = never). */
    fun lastCount(context: Context): Pair<Int, Long> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getInt("pending", 0) to prefs.getLong("read_at", 0L)
    }

    fun saveCount(context: Context, pending: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("pending", pending)
            .putLong("read_at", System.currentTimeMillis())
            .apply()
    }

    private fun problem(kind: OutboxProblem.Kind) = OutboxProblem(kind, problemText(kind))
}

/** The one line shown for each connection problem. */
fun problemText(kind: OutboxProblem.Kind): String = when (kind) {
    OutboxProblem.Kind.NOT_SET_UP -> "Not set up: add hubUrl to pact.local.json and rebuild."
    OutboxProblem.Kind.NO_TOKEN -> "No token yet: put the Mac's token in files/hub/token."
    OutboxProblem.Kind.NO_VPN -> "Tailscale is off on this phone."
    OutboxProblem.Kind.UNREACHABLE -> "Can't reach the Mac. Is it awake, with Hub open and Tailscale on?"
    OutboxProblem.Kind.REFUSED -> "The Mac refused this phone's token."
    OutboxProblem.Kind.FORBIDDEN -> "The Mac doesn't allow this phone."
    OutboxProblem.Kind.LOCKED -> "The Mac locked the Outbox after wrong tokens. Try again later."
    OutboxProblem.Kind.OTHER -> "Something went wrong."
}

/** 401, 403 and 429 mean the phone itself isn't let in; anything else is the request's own answer. */
fun tokenProblem(code: Int): OutboxProblem.Kind? = when (code) {
    401 -> OutboxProblem.Kind.REFUSED
    403 -> OutboxProblem.Kind.FORBIDDEN
    429 -> OutboxProblem.Kind.LOCKED
    else -> null
}

internal fun parseJson(text: String): JSONObject =
    runCatching { JSONObject(text) }.getOrElse { JSONObject() }

/** Lowercase hex SHA-256 of the UTF-8 bytes: what Send carries so the Mac sends only the text that was saved. */
fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
