package app.pact.hotspot

import android.content.Context
import app.pact.helper.Helper

/**
 * Turns Wi-Fi tethering on or off through Pact's helper, starting it first if needed. When
 * the helper can't start or answer, taps the Quick Settings tile instead ([QsTile]).
 */
object Hotspot {
    @JvmStatic
    fun set(context: Context, on: Boolean): String {
        if (!Helper.isRunning(context)) {
            val why = Helper.ensureRunning(context, "hotspot request")
            if (!Helper.isRunning(context)) return "helper not running: $why; ${QsTile.set(context, on)}"
        }
        val reply = Helper.request(context, if (on) "tether on" else "tether off")
        return reply ?: "helper did not answer; ${QsTile.set(context, on)}"
    }

    @JvmStatic
    fun helperState(context: Context): String = when {
        Helper.isRunning(context) -> "running"
        !Helper.isPaired(context) -> "not paired"
        else -> "not running"
    }
}
