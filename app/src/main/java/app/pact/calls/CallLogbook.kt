package app.pact.calls

import android.content.Context
import android.media.AudioManager
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.Settings
import app.pact.enforce.BankMode
import app.pact.enforce.KillSwitch
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * One text file a call in files/calls/logs, for finding out later what went wrong: what Pact did,
 * and what the recorder saw. Copied to the Mac. No names, numbers or device names.
 */
object CallLogbook {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    fun folder(context: Context) = File(context.filesDir, "calls/logs").apply { mkdirs() }

    private fun file(context: Context, stamp: String) = File(folder(context), "$stamp.txt")

    @Synchronized
    fun add(context: Context, stamp: String, text: String) {
        runCatching { file(context, stamp).appendText("${LocalTime.now().format(CLOCK)} pact  $text\n") }
    }

    /** The recorder's own lines, which start with seconds into the recording. */
    @Synchronized
    fun addRecorder(context: Context, stamp: String, lines: List<String>) {
        if (lines.isEmpty()) return
        runCatching { file(context, stamp).appendText(lines.joinToString("") { "${LocalTime.now().format(CLOCK)} rec   $it\n" }) }
    }

    /** What could get in a recording's way, in one line; logged when it changes. */
    fun surroundings(context: Context): String {
        val r = context.contentResolver
        val power = context.getSystemService(PowerManager::class.java)
        return listOf(
            "USB debugging ${if (Settings.Global.getInt(r, Settings.Global.ADB_ENABLED, 0) == 1) "on" else "off"}",
            "payment mode ${if (BankMode.isActive(context)) "ON" else "off"}",
            "kill switch ${if (KillSwitch.isOn(context)) "ON" else "off"}",
            "screen ${if (power?.isInteractive == true) "on" else "off"}",
            "battery saver ${if (power?.isPowerSaveMode == true) "ON" else "off"}",
        ).joinToString()
    }

    fun battery(context: Context): String =
        "battery ${context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%"

    fun mode(mode: Int): String = when (mode) {
        AudioManager.MODE_IN_CALL -> "phone call"
        AudioManager.MODE_IN_COMMUNICATION -> "app call"
        AudioManager.MODE_RINGTONE -> "ringing"
        AudioManager.MODE_NORMAL -> "no call"
        else -> "mode $mode"
    }
}
