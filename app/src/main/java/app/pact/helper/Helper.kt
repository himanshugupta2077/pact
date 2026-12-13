package app.pact.helper

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.util.Log
import app.pact.enforce.BankMode
import app.pact.util.ModuleLog
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit

/**
 * Starts and talks to [HelperMain]. Start = switch wireless debugging on for a few
 * seconds, connect to the phone's own adbd with Pact's paired key, launch the helper with
 * app_process, switch wireless debugging back off. Needs Wi-Fi and a one-time pairing.
 *
 * Off Wi-Fi it uses adb's plain TCP port on 127.0.0.1 instead. That port stays open from
 * the first start (or `pact-unlock helper`) until the phone restarts, through payment mode
 * and the kill switch, so the helper comes back on mobile data alone.
 */
object Helper {
    private const val TAG = "PactHelper"
    private const val ADB_WIFI = "adb_wifi_enabled"

    /** True while a start has wireless debugging on, so Protection leaves it alone. */
    @Volatile
    var starting = false
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("pact_helper", Context.MODE_PRIVATE)

    fun isPaired(context: Context) = prefs(context).getBoolean("paired", false)

    fun lastNote(context: Context): String = prefs(context).getString("note", "").orEmpty()

    private fun note(context: Context, text: String) {
        prefs(context).edit().putString("note", text).putLong("note_at", System.currentTimeMillis()).apply()
        ModuleLog.log(context, "helper", text)
        Log.i(TAG, text)
    }

    /** Secret the helper gets at start; only requests carrying it are answered. */
    fun token(context: Context): String {
        val file = File(context.noBackupFilesDir, "helper_token")
        file.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.length >= 32 }?.let { return it }
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it) }
        file.writeText(token)
        return token
    }

    /** One command to the running helper. Null when it isn't running. */
    fun request(context: Context, command: String, timeoutMs: Int = 20_000): String? = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), HelperMain.PORT), 1_000)
            socket.soTimeout = timeoutMs
            socket.outputStream.write("${token(context)} $command\n".toByteArray())
            socket.outputStream.flush()
            socket.inputStream.bufferedReader().readLine()
        }
    }.getOrNull()

    /** Running and started from the installed APK (an old one is told to exit). */
    fun isRunning(context: Context): Boolean {
        val reply = request(context, "ping", 3_000) ?: return false
        if (reply == "ok ${context.applicationInfo.sourceDir}") return true
        request(context, "exit", 3_000)
        Thread.sleep(500)
        return false
    }

    fun stop(context: Context) {
        request(context, "exit", 3_000)
    }

    /** Shell command that starts the helper; also used by the Mac over USB (tools/pact-helper). */
    fun startCommand(context: Context): String {
        val apk = context.applicationInfo.sourceDir
        // The short wait keeps the adb stream open until the helper has left its session.
        return "CLASSPATH='$apk' setsid app_process /system/bin ${HelperMain::class.java.name} " +
            "${token(context)} '$apk' </dev/null >/dev/null 2>&1 & sleep 1; echo started"
    }

    /** Pairs Pact with wireless debugging, using the code shown on the pairing dialog. */
    @Synchronized
    fun pair(context: Context, host: String, port: Int, code: String): String {
        return try {
            Manager(context).use { m ->
                m.setHostAddress(host)
                if (m.pair(port, code)) {
                    prefs(context).edit().putBoolean("paired", true).apply()
                    note(context, "paired with wireless debugging")
                    "paired"
                } else {
                    "pairing failed"
                }
            }
        } catch (e: Exception) {
            note(context, "pairing failed: ${e.message ?: e}")
            "pairing failed: ${e.message ?: e}"
        }
    }

    /** Starts the helper if it isn't running. Blocking; call off the main thread. */
    @Synchronized
    fun ensureRunning(context: Context, reason: String): String {
        if (isRunning(context)) return "running"
        val blocked = when {
            BankMode.isActive(context) -> "waiting: payment mode is on"
            app.pact.enforce.KillSwitch.isOn(context) -> "waiting: kill switch is on"
            else -> null
        }
        if (blocked != null) return wait(context, blocked)
        // adb's own TCP port needs no Wi-Fi: first choice whenever it is open. Right after
        // payment mode or the kill switch adbd is still restarting, so give it a few seconds.
        val adbOn = Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        if (localPortOpen() || (adbOn && waitForPort(6_000))) {
            val result = startLocal(context, reason)
            if (result == "started") return result
            if (!onWifi(context)) return result
        }
        val why = when {
            !isPaired(context) -> "not paired: run pact-unlock pair from the Mac"
            !onWifi(context) -> "waiting for Wi-Fi (adb port $LOCAL_PORT is closed until pact-unlock helper or Wi-Fi opens it)"
            else -> null
        }
        if (why != null) return wait(context, why)
        return startOverWifi(context, reason)
    }

    private fun wait(context: Context, why: String): String {
        if (why != lastNote(context)) note(context, why)
        return why
    }

    /** Over adb's plain TCP port on 127.0.0.1, with Pact's key. Works on mobile data alone. */
    private fun startLocal(context: Context, reason: String): String = try {
        Manager(context).use { m ->
            if (!m.connect("127.0.0.1", LOCAL_PORT)) throw IllegalStateException("adb port $LOCAL_PORT refused Pact's key")
            launch(context, m)
        }
        answered(context, "$reason, adb port $LOCAL_PORT")
    } catch (e: Exception) {
        val text = "start over adb port $LOCAL_PORT failed ($reason): ${e.message ?: e.javaClass.simpleName}"
        note(context, text)
        text
    }

    /**
     * Over wireless debugging, which Android allows only on Wi-Fi. While connected it also
     * opens adb's TCP port (as `adb tcpip` does), so later starts need no Wi-Fi until a reboot.
     */
    private fun startOverWifi(context: Context, reason: String): String {
        val resolver = context.contentResolver
        val dev = Settings.Global.getInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
        val wifiAdb = Settings.Global.getInt(resolver, ADB_WIFI, 0)
        starting = true
        try {
            if (dev == 0) Settings.Global.putInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
            if (wifiAdb == 0) Settings.Global.putInt(resolver, ADB_WIFI, 1)
            Manager(context).use { m ->
                if (!connect(context, m)) throw IllegalStateException("could not reach wireless debugging")
                if (!localPortOpen()) {
                    // adbd answers, then restarts listening on the port; this connection ends.
                    runCatching { m.openStream("tcpip:$LOCAL_PORT").use { drain(it, m, "restarting") } }
                    note(context, "asked adb to open port $LOCAL_PORT")
                } else {
                    launch(context, m)
                    return answered(context, reason)
                }
            }
            repeat(40) {
                if (localPortOpen()) {
                    Thread.sleep(500)
                    val result = startLocal(context, reason)
                    if (result == "started") return result
                    // Pact's key is trusted over TLS but not on the plain port: use TLS once more.
                    Manager(context).use { m ->
                        if (!connect(context, m)) throw IllegalStateException("could not reach wireless debugging after opening port $LOCAL_PORT")
                        launch(context, m)
                    }
                    return answered(context, reason)
                }
                Thread.sleep(250)
            }
            throw IllegalStateException("adb port $LOCAL_PORT did not open")
        } catch (e: Exception) {
            val text = "start failed ($reason): ${e.message ?: e.javaClass.simpleName}"
            note(context, text)
            return text
        } finally {
            if (wifiAdb == 0) runCatching { Settings.Global.putInt(resolver, ADB_WIFI, 0) }
            // Developer options stay on: switching them off would end the helper again.
            starting = false
        }
    }

    /** Runs the start command on an open adb connection. */
    private fun launch(context: Context, m: Manager) {
        m.openStream("shell:${startCommand(context)}").use { drain(it, m, "started") }
    }

    /**
     * Reads a stream until [until] shows up or it ends. On the plain TCP port adbd can leave
     * the stream open after the command ends, so after 8 s the connection is closed instead.
     */
    private fun drain(stream: io.github.muntashirakon.adb.AdbStream, m: Manager, until: String? = null) {
        val input = stream.openInputStream()
        val guard = Thread {
            try {
                Thread.sleep(8_000)
                runCatching { m.close() }
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; start() }
        val seen = StringBuilder()
        val buf = ByteArray(512)
        runCatching {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                seen.append(String(buf, 0, n))
                if (until != null && seen.contains(until)) break
            }
        }
        guard.interrupt()
    }

    /** Waits up to 5 s for the new helper to answer. */
    private fun answered(context: Context, reason: String): String {
        repeat(20) {
            if (request(context, "ping", 1_000)?.startsWith("ok ") == true) {
                note(context, "helper started ($reason)")
                return "started"
            }
            Thread.sleep(250)
        }
        note(context, "helper did not answer after start ($reason)")
        return "did not answer"
    }

    /**
     * adb's plain TCP port, open from `adb tcpip` until the phone restarts. Not the standard
     * 5555, which mass scanners probe; adbd still listens on every interface (see AdbPrompt).
     */
    const val LOCAL_PORT = 47235

    private fun waitForPort(ms: Long): Boolean {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            if (localPortOpen()) return true
            Thread.sleep(500)
        }
        return false
    }

    fun localPortOpen(): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), LOCAL_PORT), 500) }
        true
    }.getOrDefault(false)

    /** adbd publishes its TLS port in a property; mDNS discovery is the slower fallback. */
    private fun connect(context: Context, m: Manager): Boolean {
        repeat(20) {
            val port = runCatching {
                Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                    .invoke(null, "service.adb.tls.port") as String
            }.getOrNull()?.toIntOrNull()
            if (port != null && port > 0) {
                if (runCatching { m.connect("127.0.0.1", port) }.getOrDefault(false)) return true
            }
            Thread.sleep(250)
        }
        return m.connectTls(context, 20_000)
    }

    fun onWifi(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.any { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@any false
            // Android 16 lists the phone's own hotspot as a Wi-Fi "local network": not a Wi-Fi join.
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !(Build.VERSION.SDK_INT >= 35 && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK))
        }
    }

    private class Manager(context: Context) : AbsAdbConnectionManager() {
        private val keys = AdbKeys(context)

        init {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(10, TimeUnit.SECONDS)
        }

        override fun getPrivateKey(): PrivateKey = keys.privateKey
        override fun getCertificate(): Certificate = keys.certificate
        override fun getDeviceName(): String = "pact"
    }
}
