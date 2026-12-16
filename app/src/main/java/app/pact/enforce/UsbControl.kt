package app.pact.enforce

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.provider.Settings
import android.util.Log
import app.pact.PactApp
import app.pact.data.FocusStore
import app.pact.helper.Helper
import app.pact.hotspot.Hotspot
import app.pact.hotspot.Relay
import app.pact.modules.Module

/**
 * Commands from the Mac over adb (tools/pact-unlock). The receiver needs the DUMP
 * permission, which the adb shell holds and other apps only get when a computer grants it.
 * Unlocking also needs the phone plugged in with USB debugging on.
 */
class UsbControl : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as PactApp
        val reply = when (intent.action) {
            ACTION_UNLOCK -> {
                if (!usbConnected(context)) {
                    resultData = "refused: the phone is not plugged in with USB debugging on"
                    return
                }
                app.lock.unlock(intent.getIntExtra("minutes", 15))
                "unlocked for ${app.lock.remainingMs() / 60_000L + 1} min"
            }
            ACTION_RESET_TODAY -> {
                if (!usbConnected(context)) {
                    resultData = "refused: the phone is not plugged in with USB debugging on"
                    return
                }
                val cleared = app.usage.resetToday()
                if (cleared == null) {
                    "usage access is off; nothing reset"
                } else {
                    app.engine.refreshUsage(force = true)
                    "today's time reset ($cleared apps cleared)"
                }
            }
            ACTION_ALLOW_SITE -> {
                if (!usbConnected(context)) {
                    resultData = "refused: the phone is not plugged in with USB debugging on"
                    return
                }
                val hosts = intent.getStringExtra("sites").orEmpty().split(',')
                    .mapNotNull { FocusStore.hostOf(it) }
                for (host in hosts) app.focus.removeSite(host, bypassLock = true)
                "allowed ${hosts.joinToString(", ").ifEmpty { "nothing" }}; " +
                    "blocked now: ${app.focus.blockedSites.value.sorted().joinToString(", ")}"
            }
            ACTION_LIMITS -> {
                if (!usbConnected(context)) {
                    resultData = "refused: the phone is not plugged in with USB debugging on"
                    return
                }
                val on = intent.getBooleanExtra("on", true)
                app.modules.set(Module.LIMITS, on, bypassLock = true)
                if (on) "limits on" else "limits off: no app is blocked, time is still counted"
            }
            ACTION_MODULE -> {
                if (!usbConnected(context)) {
                    resultData = "refused: the phone is not plugged in with USB debugging on"
                    return
                }
                val id = intent.getStringExtra("id").orEmpty()
                val module = Module.byId(id)
                if (module == null) {
                    "unknown module '$id'; modules: ${Module.entries.joinToString(", ") { it.id }}"
                } else {
                    app.modules.set(module, intent.getBooleanExtra("on", true), bypassLock = true)
                    "${module.title}: ${if (app.modules.isOn(module)) "on" else "off"}"
                }
            }
            ACTION_HOTSPOT -> {
                val on = intent.getBooleanExtra("on", true)
                val pending = goAsync()
                Thread {
                    val text = Hotspot.set(context, on)
                    Relay.log(context, "hotspot ${if (on) "on" else "off"} from the Mac over USB: $text")
                    pending.resultData = text
                    pending.finish()
                }.start()
                return
            }
            ACTION_HELPER_COMMAND -> {
                if (!usbConnected(context)) {
                    resultData = "refused: the phone is not plugged in with USB debugging on"
                    return
                }
                Helper.startCommand(context)
            }
            ACTION_PAIR -> {
                if (!usbConnected(context)) {
                    resultData = "refused: the phone is not plugged in with USB debugging on"
                    return
                }
                val host = intent.getStringExtra("host") ?: "127.0.0.1"
                val port = intent.getIntExtra("port", 0)
                val code = intent.getStringExtra("code").orEmpty()
                val pending = goAsync()
                Thread {
                    val text = Helper.pair(context, host, port, code)
                    pending.resultData = text
                    pending.finish()
                }.start()
                return
            }
            ACTION_HELPER -> {
                val pending = goAsync()
                Thread {
                    val text = Helper.ensureRunning(context, "asked from the Mac")
                    pending.resultData = text
                    pending.finish()
                }.start()
                return
            }
            ACTION_LOCK -> {
                app.lock.lock()
                "locked"
            }
            ACTION_RELEASE -> {
                PactAdmin.release(context)
                "device admin off; adb uninstall app.pact works now"
            }
            ACTION_STATUS -> {
                val pending = goAsync()
                Thread {
                    pending.resultData = status(context, app)
                    pending.finish()
                }.start()
                return
            }
            else -> return
        }
        Log.i("PactUsb", reply)
        resultData = reply
    }

    private fun status(context: Context, app: PactApp): String = buildString {
                append(if (KillSwitch.isOn(context)) "PAYMENT SWITCH ON; " else "")
                val left = app.lock.remainingMs()
                append(if (left > 0L) "unlocked, ${left / 60_000L + 1} min left" else "locked")
                append("; device admin ")
                append(if (PactAdmin.isActive(context)) "on" else "off")
                append("; helper ")
                append(if (Helper.isRunning(context)) "running" else "not running")
                append(if (Helper.isPaired(context)) ", paired" else ", NOT paired")
                for (m in Module.entries) {
                    append("\n  ")
                    append(m.id.padEnd(16))
                    append(if (app.modules.isOn(m)) "on" else "off")
                }
    }

    private fun usbConnected(context: Context): Boolean {
        val battery = context.applicationContext
            .registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val adb = Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0)
        return plugged != 0 && adb == 1
    }

    companion object {
        const val ACTION_UNLOCK = "app.pact.UNLOCK"
        const val ACTION_RESET_TODAY = "app.pact.RESET_TODAY"
        const val ACTION_ALLOW_SITE = "app.pact.ALLOW_SITE"
        const val ACTION_LIMITS = "app.pact.LIMITS"
        const val ACTION_LOCK = "app.pact.LOCK"
        const val ACTION_PAIR = "app.pact.PAIR"
        const val ACTION_MODULE = "app.pact.MODULE"
        const val ACTION_HOTSPOT = "app.pact.HOTSPOT"
        const val ACTION_HELPER_COMMAND = "app.pact.HELPER_COMMAND"
        const val ACTION_HELPER = "app.pact.HELPER"
        const val ACTION_RELEASE = "app.pact.RELEASE_ADMIN"
        const val ACTION_STATUS = "app.pact.STATUS"
    }
}
