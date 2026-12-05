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
        val why = when {
            BankMode.isActive(context) -> "waiting: payment mode is on"
            app.pact.enforce.KillSwitch.isOn(context) -> "waiting: kill switch is on"
            !isPaired(context) -> "not paired: run pact-unlock pair from the Mac"
            !onWifi(context) -> "waiting for Wi-Fi"
            else -> null
        }
        if (why != null) {
            if (why != lastNote(context)) note(context, why)
            return why
        }
        val resolver = context.contentResolver
        val dev = Settings.Global.getInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
        val wifiAdb = Settings.Global.getInt(resolver, ADB_WIFI, 0)
        starting = true
        try {
            if (dev == 0) Settings.Global.putInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
            if (wifiAdb == 0) Settings.Global.putInt(resolver, ADB_WIFI, 1)
            val command = startCommand(context)
            Manager(context).use { m ->
                if (!connect(context, m)) throw IllegalStateException("could not reach wireless debugging")
                m.openStream("shell:$command").use { stream ->
                    val input = stream.openInputStream()
                    val buf = ByteArray(512)
                    // The stream reports "closed" instead of end of data once the command ends.
                    runCatching { while (input.read(buf) >= 0) Unit }
                }
            }
            repeat(20) {
                if (request(context, "ping", 1_000)?.startsWith("ok ") == true) {
                    note(context, "helper started ($reason)")
                    return "started"
                }
                Thread.sleep(250)
            }
            note(context, "helper did not answer after start ($reason)")
            return "did not answer"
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
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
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
