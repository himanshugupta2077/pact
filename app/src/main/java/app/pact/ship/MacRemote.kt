package app.pact.ship

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import android.util.Log
import app.pact.BuildConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/** What is playing on the Mac. */
data class NowPlaying(
    val title: String,
    val artist: String?,
    val album: String?,
    val app: String?,
    val playing: Boolean,
)

/** The Mac's volume and media, as it last answered. */
data class RemoteState(
    /** 0 to 1, or null when the output has no volume control. */
    val volume: Float?,
    val muted: Boolean,
    val output: String?,
    /** The toolkit may send media keys (it has Accessibility). */
    val keys: Boolean,
    val now: NowPlaying?,
    val artKey: String?,
    val fetchedAtMs: Long,
)

/**
 * Pact's remote for the Mac: its volume and what it plays, straight from the menu bar app over
 * Tailscale (the same listener and token as the Instagram alerts, at /remote). Each answer also
 * carries the Mac's status, which goes to [MacStatus] so the Mac lines stay fresh.
 *
 * A tap draws its result at once and sends the full value, one request at a time. Each tap
 * builds on what the phone last drew, and an answer to an older tap never moves the volume back.
 * A Mac that doesn't answer within 1.5 s counts as unreachable for a minute, so the controls
 * grey at once instead of every tap waiting.
 */
object MacRemote {
    private const val TAG = "PactRemote"
    private const val PREFS = "pact_remote"
    private const val KEY_JSON = "state"
    private const val KEY_AT = "fetched_at"
    private const val KEY_FAIL = "failed_at"
    private const val KEY_ART = "art_key"
    /** One step of the Mac's own volume keys. */
    const val STEP = 1f / 16
    const val UNREACHABLE_MS = 60_000L

    private val network = Executors.newSingleThreadExecutor()
    private val taps = AtomicLong()

    /** What the last tap drew and hasn't been answered yet. Read on any thread, written under the lock. */
    private val lock = Any()
    @Volatile private var drawnVolume: Float? = null
    @Volatile private var drawnMuted: Boolean? = null
    @Volatile private var drawnPlaying: Boolean? = null

    /** Anyone who wants a redraw after a change: the widget sets it. */
    @Volatile var onChange: ((Context) -> Unit)? = null

    val configured: Boolean get() = BuildConfig.MAC_ALERT_URL.isNotBlank()

    private val remoteUrl: String
        get() = BuildConfig.MAC_ALERT_URL.substringBeforeLast('/') + "/remote"

    /** The kept state with what the latest taps drew on top. */
    fun shown(context: Context): RemoteState? {
        val base = cached(context) ?: return null
        val now = base.now?.let { n -> drawnPlaying?.let { n.copy(playing = it) } ?: n }
        return base.copy(volume = drawnVolume ?: base.volume, muted = drawnMuted ?: base.muted, now = now)
    }

    fun cached(context: Context): RemoteState? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val text = prefs.getString(KEY_JSON, null) ?: return null
        return runCatching { parse(text, prefs.getLong(KEY_AT, 0L)) }.getOrNull()
    }

    /** When the Mac last failed to answer, 0 if it answered since. */
    fun failedAt(context: Context): Long = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_FAIL, 0L)

    fun unreachable(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val failed = failedAt(context)
        return failed > 0 && nowMs - failed < UNREACHABLE_MS
    }

    fun cover(context: Context): Bitmap? {
        val file = artFile(context)
        if (!file.isFile) return null
        return runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull()
    }

    /** Asks the Mac for its state. Returns at once; [onChange] runs when it answers. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        network.execute { call(app, null, taps.get()) }
    }

    /** Asks and waits: for the background loop and unlock, already off the main thread. */
    fun refreshNow(context: Context): Boolean = call(context.applicationContext, null, taps.get())

    /**
     * Only the Mac's status (battery, network, CPU, memory, temperatures, disk), for the live
     * gauges. A miss says nothing about the remote, so it does not grey the controls. Blocking.
     */
    fun live(context: Context): Boolean = runCatching {
        val conn = open(context, "?only=mac") ?: return false
        val text = try {
            conn.connectTimeout = 1_500
            conn.readTimeout = 3_000
            if (conn.responseCode !in 200..299) return false
            conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
        val mac = JSONObject(text).optJSONObject("mac") ?: return false
        MacStatus.store(context, mac.toString())
        true
    }.getOrDefault(false)

    /** The Mac's daily timers as it sends them, or null when it can't be reached. Blocking. */
    fun timers(context: Context): String? = runCatching {
        val conn = open(context, "?only=timers") ?: return null
        try {
            conn.connectTimeout = 1_500
            conn.readTimeout = 3_000
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().readText() else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    /** A tap: "down", "up", "mute", "playpause", "next" or "prev". Draws its result at once, then sends it. */
    fun tap(context: Context, action: String) {
        val app = context.applicationContext
        val state = shown(app)
        val body = JSONObject()
        val seq: Long
        synchronized(lock) {
            seq = taps.incrementAndGet()
            when (action) {
                "down", "up" -> {
                    val from = state?.volume ?: return refresh(app)
                    // Up from mute unmutes at the same level; down while muted stays muted.
                    val next = steppedVolume(from, action == "up")
                    drawnVolume = next
                    if (action == "up") drawnMuted = false
                    body.put("action", "volume").put("value", next.toDouble())
                }
                "mute" -> {
                    val next = !(state?.muted ?: false)
                    drawnMuted = next
                    body.put("action", "mute").put("value", next)
                }
                "playpause" -> {
                    state?.now?.let { drawnPlaying = !it.playing }
                    body.put("action", action)
                }
                "next", "prev" -> body.put("action", action)
                else -> return
            }
        }
        onChange?.invoke(app)
        network.execute { call(app, body, seq) }
    }

    /** One request. True when the Mac answered. Runs on [network] or a background thread. */
    private fun call(context: Context, body: JSONObject?, seq: Long): Boolean {
        val ok = runCatching { request(context, body) }.onFailure { Log.i(TAG, "remote failed: ${it.message}") }.getOrNull()
        synchronized(lock) {
            // Only the answer to the latest tap may replace what the taps drew.
            if (seq == taps.get()) {
                drawnVolume = null
                drawnMuted = null
                drawnPlaying = null
            }
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (ok == null) {
            prefs.edit().putLong(KEY_FAIL, System.currentTimeMillis()).apply()
        }
        onChange?.invoke(context)
        return ok != null
    }

    /**
     * Tells the Mac to sleep, and when to wake (null: when the lid opens). Blocking. Tells
     * "never reached" from "no answer", because after the second one the Mac may be asleep.
     */
    fun sleep(context: Context, wakeAtMs: Long?): SleepAnswer {
        val app = context.applicationContext
        val conn = runCatching { open(app, "") }.getOrNull()
            ?: return SleepAnswer.No("I can't reach the Mac. Is Tailscale on?")
        try {
            conn.connectTimeout = 5_000
            conn.readTimeout = 10_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = JSONObject().put("action", "sleep")
            if (wakeAtMs != null) body.put("wake_at", wakeAtMs / 1000)
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            val out = runCatching { conn.outputStream }.getOrElse {
                return SleepAnswer.No("The Mac didn't answer. It may be asleep or offline.")
            }
            val row = runCatching {
                out.use { it.write(bytes) }
                if (conn.responseCode == 400) return SleepAnswer.No("The Mac's menu bar app needs an update.")
                if (conn.responseCode !in 200..299) return SleepAnswer.No("The Mac refused (${conn.responseCode}).")
                JSONObject(conn.inputStream.bufferedReader().readText()).getJSONObject("sleep")
            }.getOrElse { return SleepAnswer.Unknown }
            return if (row.optBoolean("ok")) SleepAnswer.Ok else SleepAnswer.No(row.optString("why").ifBlank { "The Mac said no." })
        } finally {
            conn.disconnect()
        }
    }

    /** A connection to the Mac's /remote with the token, or null when it can't be tried. */
    private fun open(context: Context, query: String): HttpURLConnection? {
        if (!configured) return null
        val token = File(context.filesDir, "macalert/token").takeIf { it.isFile }?.readText()?.trim()
            ?.takeIf { it.length >= 16 } ?: return null
        // Bound to the VPN: the Mac's address must never be tried over a carrier.
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val net = cm?.activeNetwork ?: return null
        if (cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) return null
        val conn = net.openConnection(URL(remoteUrl + query)) as HttpURLConnection
        conn.setRequestProperty("Authorization", "Bearer $token")
        return conn
    }

    private fun request(context: Context, body: JSONObject?): Unit? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val have = prefs.getString(KEY_ART, null).orEmpty()
        val conn = open(context, "?have=" + URLEncoder.encode(have, "UTF-8")) ?: return null
        val text = try {
            conn.connectTimeout = 1_500
            conn.readTimeout = 5_000
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(bytes) }
            }
            if (conn.responseCode !in 200..299) {
                Log.i(TAG, "remote http ${conn.responseCode}")
                return null
            }
            conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
        val json = JSONObject(text)
        json.optJSONObject("mac")?.let { MacStatus.store(context, it.toString()) }
        val art = json.optString("art")
        val artKey = json.optString("art_key").ifBlank { null }
        val edit = prefs.edit()
        when {
            art.isNotEmpty() && artKey != null -> {
                val bytes = Base64.decode(art, Base64.DEFAULT)
                artFile(context).apply { parentFile?.mkdirs() }.writeBytes(bytes)
                edit.putString(KEY_ART, artKey)
            }
            artKey == null -> {
                artFile(context).delete()
                edit.remove(KEY_ART)
            }
        }
        json.remove("art")
        json.remove("mac")
        edit.putString(KEY_JSON, json.toString())
            .putLong(KEY_AT, System.currentTimeMillis())
            .putLong(KEY_FAIL, 0L)
            .apply()
        return Unit
    }

    private fun artFile(context: Context) = File(context.filesDir, "remote/cover.jpg")

    fun parse(text: String, fetchedAtMs: Long): RemoteState {
        val json = JSONObject(text)
        val now = json.optJSONObject("now")?.let { n ->
            val title = n.optString("title")
            if (title.isBlank()) null else NowPlaying(
                title = title,
                artist = n.optString("artist").ifBlank { null },
                album = n.optString("album").ifBlank { null },
                app = n.optString("app").ifBlank { null },
                playing = n.optBoolean("playing"),
            )
        }
        return RemoteState(
            volume = if (json.has("volume") && !json.isNull("volume")) json.getDouble("volume").toFloat() else null,
            muted = json.optBoolean("muted"),
            output = json.optString("output").ifBlank { null },
            keys = json.optBoolean("keys", true),
            now = now,
            artKey = json.optString("art_key").ifBlank { null },
            fetchedAtMs = fetchedAtMs,
        )
    }
}

/** One volume-key step up or down from [from], landing on the Mac's sixteenths. */
fun steppedVolume(from: Float, up: Boolean): Float {
    val step = Math.round(from / MacRemote.STEP) + if (up) 1 else -1
    return (step * MacRemote.STEP).coerceIn(0f, 1f)
}
