package app.pact.modules

import android.content.Context
import app.pact.data.EditLock
import app.pact.data.FocusStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Pact's parts, each switched on or off on its own. */
enum class Module(val id: String, val title: String, val blurb: String, val defaultOn: Boolean) {
    SCREEN_TIME("screen-time", "Screen time", "Counts time in each app and sends the day to your server.", true),
    DAILY_TIMERS("daily-timers", "Daily timers", "The Mac's three daily limits, counted down in the status bar and the notifications.", true),
    LIMITS("limits", "Limits", "Blocks an app or group when its daily time or hours run out.", false),
    WEBSITES("websites", "Websites", "Closes blocked sites in browsers.", true),
    BLACK_AND_WHITE("black-and-white", "Black and white", "Keeps the screen grey, with color for calls, photos and chosen apps.", true),
    PAYMENT("payment", "Payment mode", "While a payment app is open, switches off what it objects to, then puts it all back.", true),
    PROTECTION("protection", "Protection", "Keeps Pact running, its pages in Settings closed, and limits, hours and sites locked to the Mac.", true),
    HELPER("helper", "Helper", "Pact's own shell-level helper, started over wireless debugging. Replaces Shizuku.", true),
    HOTSPOT("hotspot", "Hotspot", "Turns the Wi-Fi hotspot on when the Mac loses internet.", true),
    MAC_ALERTS("mac-alerts", "Instagram to Mac", "Sends Instagram notifications to the Mac, which alerts you for the people it watches, and clears them here.", true),
    CODE_TO_MAC("code-to-mac", "Codes to Mac", "Copies the one-time code in a new text message to the Mac's clipboard.", true),
    CALLS("calls", "Call recorder", "Records every call, both sides, as it happens: phone calls and calls in any app.", false),
    OUTBOX("outbox", "Outbox", "Messages an AI drafted for you on the Mac: review, edit and send them from here.", true),
    ;

    /** Switched only from the Mac: turning one of these off on the phone would lift the blocks. */
    val locked: Boolean get() = this == LIMITS || this == WEBSITES || this == PROTECTION

    companion object {
        fun byId(id: String): Module? = entries.firstOrNull { it.id == id }
    }
}

/** On/off state of every [Module]. Black and white keeps its old switch in [FocusStore]. */
class Modules(
    private val context: Context,
    private val lock: EditLock,
    private val focus: FocusStore,
    private val offByDefault: Set<Module> = emptySet(),
) {
    private val prefs = context.getSharedPreferences("pact_modules", Context.MODE_PRIVATE)

    init {
        // The limits switch used to live in pact_focus (c3ee478).
        val old = context.getSharedPreferences("pact_focus", Context.MODE_PRIVATE)
        if (!prefs.contains(Module.LIMITS.id) && old.contains("app_limits")) {
            prefs.edit().putBoolean(Module.LIMITS.id, old.getBoolean("app_limits", false)).apply()
            old.edit().remove("app_limits").apply()
        }
    }

    private val _state = MutableStateFlow(read())
    val state: StateFlow<Map<Module, Boolean>> = _state

    private fun read(): Map<Module, Boolean> = Module.entries.associateWith { m ->
        if (m == Module.BLACK_AND_WHITE) focus.grayscale.value else prefs.getBoolean(m.id, defaultOn(m))
    }

    private fun defaultOn(m: Module) = m.defaultOn && m !in offByDefault

    fun isOn(module: Module): Boolean = _state.value[module] ?: defaultOn(module)

    /** From the phone a [Module.locked] one follows the USB edit lock; the Mac passes [bypassLock]. */
    @Synchronized
    fun set(module: Module, on: Boolean, bypassLock: Boolean = false): Boolean {
        if (module.locked && !bypassLock && !lock.isUnlocked()) return false
        if (module == Module.BLACK_AND_WHITE) {
            if (focus.grayscale.value != on) app.pact.enforce.ColourLog.add(context, if (on) "module-on" else "module-off", 0)
            focus.setGrayscale(on)
        } else {
            prefs.edit().putBoolean(module.id, on).apply()
        }
        val was = _state.value[module]
        _state.value = read()
        if (was != on) {
            app.pact.util.ModuleLog.log(
                context, "modules", "${module.id} ${if (on) "on" else "off"} from ${if (bypassLock) "the Mac" else "the phone"}",
            )
        }
        return true
    }
}
