package app.pact.enforce

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.pact.PactApp

/**
 * Starts Pact after a reboot or an update: turns its accessibility service back on, and
 * creating [PactApp] starts the modules (hotspot relay, helper watch, uploads). Alarms are gone after both,
 * so the Mac's wake time is set again.
 */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!KillSwitch.isOn(context)) SecureSettings.ensureAccessibility(context)
        (context.applicationContext as? PactApp)?.modules
        app.pact.ship.MacSleep.setAlarm(context)
    }
}
