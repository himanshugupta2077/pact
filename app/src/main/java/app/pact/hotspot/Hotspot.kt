package app.pact.hotspot

import android.content.Context
import app.pact.helper.Helper

/** Turns Wi-Fi tethering on or off through Pact's helper, starting it first if needed. */
object Hotspot {
    @JvmStatic
    fun set(context: Context, on: Boolean): String {
        if (!Helper.isRunning(context)) {
            val why = Helper.ensureRunning(context, "hotspot request")
            if (!Helper.isRunning(context)) return "helper not running: $why"
        }
        return Helper.request(context, if (on) "tether on" else "tether off") ?: "helper did not answer"
    }

    @JvmStatic
    fun helperState(context: Context): String = when {
        Helper.isRunning(context) -> "running"
        !Helper.isPaired(context) -> "not paired"
        else -> "not running"
    }
}
