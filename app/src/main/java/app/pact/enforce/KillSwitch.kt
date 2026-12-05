package app.pact.enforce

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.util.Log
import app.pact.PactApp

/**
 * The button for when a payment app still complains: switches off everything they object
 * to (every accessibility service, Pact's own too, Developer options, USB and wireless
 * debugging, the Tailscale VPN) and keeps it off until "Turn it all back on".
 *
 * The earlier state is saved first, so a crash or reboot can't lose it. If payment mode
 * was running, its saved state is taken over, since that is the real "before".
 */
object KillSwitch {
    private const val TAG = "PactKill"
    private const val ADB_WIFI = "adb_wifi_enabled"
    private const val TAILSCALE = "com.tailscale.ipn"

    private fun prefs(context: Context) = context.getSharedPreferences("pact_kill", Context.MODE_PRIVATE)

    fun isOn(context: Context): Boolean = prefs(context).getLong("since", 0L) > 0L

    fun since(context: Context): Long = prefs(context).getLong("since", 0L)

    /** What was switched off, in words, for the home screen. */
    fun switchedOff(context: Context): List<String> = prefs(context).getStringSet("off", emptySet()).orEmpty().sorted()

    @Synchronized
    fun engage(context: Context): Boolean {
        if (!SecureSettings.canWrite(context) || isOn(context)) return false
        val resolver = context.contentResolver
        val before = BankMode.abandon(context) ?: BankMode.Snapshot.read(context)
        val vpn = vpnOn(context)
        val off = mutableSetOf<String>()
        if (before.a11yServices.isNotBlank() || before.a11yEnabled == 1) off += "Accessibility services"
        if (before.dev == 1) off += "Developer options"
        if (before.adb == 1) off += "USB debugging"
        if (before.adbWifi == 1) off += "Wireless debugging"
        if (vpn) off += "VPN (Tailscale)"
        val saved = prefs(context).edit()
            .putLong("since", System.currentTimeMillis())
            .putString("a11y_services", before.a11yServices)
            .putInt("a11y_enabled", before.a11yEnabled)
            .putInt("dev", before.dev)
            .putInt("adb", before.adb)
            .putInt("adb_wifi", before.adbWifi)
            .putBoolean("vpn", vpn)
            .putStringSet("off", off)
            .commit()
        if (!saved) return false
        runCatching {
            Settings.Global.putInt(resolver, ADB_WIFI, 0)
            Settings.Global.putInt(resolver, Settings.Global.ADB_ENABLED, 0)
            Settings.Global.putInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        }.onFailure { Log.w(TAG, "could not switch everything off: ${it.message}") }
        if (vpn) tailscale(context, connect = false)
        Log.i(TAG, "on: $off")
        return true
    }

    @Synchronized
    fun release(context: Context) {
        val p = prefs(context)
        if (!isOn(context)) return
        val resolver = context.contentResolver
        runCatching {
            if (p.getInt("dev", 0) == 1) Settings.Global.putInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
            if (p.getInt("adb", 0) == 1) Settings.Global.putInt(resolver, Settings.Global.ADB_ENABLED, 1)
            if (p.getInt("adb_wifi", 0) == 1) Settings.Global.putInt(resolver, ADB_WIFI, 1)
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, p.getString("a11y_services", "").orEmpty())
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, p.getInt("a11y_enabled", 0))
        }.onFailure { Log.w(TAG, "could not restore: ${it.message}") }
        val vpn = p.getBoolean("vpn", false)
        p.edit().clear().commit()
        SecureSettings.ensureAccessibility(context)
        if (vpn) tailscale(context, connect = true)
        (context.applicationContext as? PactApp)?.kickHelper("kill switch off")
        Log.i(TAG, "off: restored")
    }

    private fun vpnOn(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    }

    /** Tailscale takes connect/disconnect broadcasts from any app. */
    private fun tailscale(context: Context, connect: Boolean) {
        val action = if (connect) "com.tailscale.ipn.CONNECT_VPN" else "com.tailscale.ipn.DISCONNECT_VPN"
        runCatching {
            context.sendBroadcast(Intent(action).setComponent(ComponentName(TAILSCALE, "$TAILSCALE.IPNReceiver")))
        }
    }
}
