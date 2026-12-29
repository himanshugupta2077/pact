package app.pact.ui.modules

import android.content.Context
import android.provider.Settings
import app.pact.BuildConfig
import app.pact.data.GroupRule
import app.pact.ui.common.windowRuleLabel
import app.pact.PactApp
import app.pact.calls.CallSender
import app.pact.calls.CallWatch
import app.pact.macalert.CodeToMac
import app.pact.macalert.MacAlert
import app.pact.enforce.BankMode
import app.pact.enforce.KillLog
import app.pact.enforce.KillSwitch
import app.pact.enforce.PactAdmin
import app.pact.helper.Helper
import app.pact.hotspot.Relay
import app.pact.modules.Module
import app.pact.outbox.OutboxClient
import app.pact.timers.DayTimers
import app.pact.timers.timerWords
import app.pact.util.hasUsageAccess

/** Traffic-light meaning, the same on every screen. */
enum class Tone { GOOD, WATCH, BAD, ACTIVE, OFF }

/** One line for a module: [lead] is shown bold, [rest] after it. */
data class ModuleStatus(val tone: Tone, val lead: String, val rest: String = "")

/** Everything the module list shows. Built off the main thread (the helper check is a socket call). */
data class ModulesSnapshot(
    val screenMs: Long = 0L,
    val status: Map<Module, ModuleStatus> = emptyMap(),
    val kill: KillState = KillState(),
)

/** The payment switch: [leftMs] until everything comes back on; this week's uses for the warning. */
data class KillState(
    val on: Boolean = false,
    val leftMs: Long = 0L,
    val weekTimes: Int = 0,
    val weekMinutes: Int = 0,
    val promise: List<String> = emptyList(),
)

/** "5 min", "1 hour". */
fun killChoice(minutes: Int): String = if (minutes % 60 == 0) "${minutes / 60} hour" else "$minutes min"

/** "12 min", "40 sec". */
fun killLeft(ms: Long): String = if (ms >= 60_000L) "${(ms + 59_999L) / 60_000L} min" else "${ms / 1000L} sec"

fun killWeek(times: Int, minutes: Int): String = when (times) {
    0 -> "Not used yet this week."
    1 -> "Used once this week, $minutes min off."
    else -> "Used $times times this week, $minutes min off."
}

/** The limits in force, one line per rule with the groups that share it: "Social, Games · allowed only 11:00 AM – 8:00 PM". */
fun killPromise(groups: List<GroupRule>): List<String> {
    val byRule = LinkedHashMap<String, MutableList<String>>()
    for (g in groups.sortedBy { it.name.lowercase() }) {
        val parts = listOfNotNull(
            windowRuleLabel(g.window, g.windowStartMinutes, g.windowEndMinutes)?.replaceFirstChar { it.lowercase() },
            if (g.hasLimit) "${g.dailyLimitMinutes} min a day" else null,
        )
        if (parts.isEmpty()) continue
        byRule.getOrPut(parts.joinToString(", ")) { ArrayList() }.add(g.name)
    }
    return byRule.map { (rule, names) -> "${names.joinToString(", ")} · $rule" }
}

object ModuleStatuses {
    fun snapshot(app: PactApp): ModulesSnapshot {
        val screenMs = runCatching {
            app.usage.foregroundMsToday().filter { it.value > 0 && !app.installed.isNoise(it.key) }.values.sum()
        }.getOrDefault(0L)
        val status = Module.entries.associateWith { m ->
            if (!app.modules.isOn(m)) ModuleStatus(Tone.OFF, "Off", offNote(m)) else runCatching { on(app, m, screenMs) }
                .getOrElse { ModuleStatus(Tone.WATCH, "On", it.message.orEmpty()) }
        }
        val (times, minutes) = KillLog.thisWeek(app)
        val promise = if (app.modules.isOn(Module.LIMITS)) killPromise(app.engine.groups()) else emptyList()
        val kill = KillState(KillSwitch.isOn(app), KillSwitch.remainingMs(app), times, minutes, promise)
        return ModulesSnapshot(screenMs, status, kill)
    }

    private fun offNote(m: Module) = when (m) {
        Module.LIMITS -> "· only counting time"
        else -> ""
    }

    private fun on(app: PactApp, m: Module, screenMs: Long): ModuleStatus = when (m) {
        Module.SCREEN_TIME -> {
            val last = app.getSharedPreferences("pact_ship", Context.MODE_PRIVATE).getLong("last_ok", 0L)
            val ago = (System.currentTimeMillis() - last) / 60_000L
            when {
                last == 0L -> ModuleStatus(Tone.WATCH, short(screenMs), "today · not sent yet")
                ago > 30 -> ModuleStatus(Tone.WATCH, short(screenMs), "today · last sent ${agoText(ago)}")
                else -> ModuleStatus(Tone.GOOD, short(screenMs), "today · sent ${agoText(ago)}")
            }
        }
        Module.DAILY_TIMERS -> {
            val running = DayTimers.lines.value.firstOrNull { it.running }
            when {
                !hasUsageAccess(app) -> ModuleStatus(Tone.BAD, "No usage access", "· see Permissions")
                !DayTimers.chipAllowed(app) -> ModuleStatus(Tone.WATCH, "No status bar chip", "· live notifications are off for Pact")
                running != null -> ModuleStatus(Tone.GOOD, running.name, "· ${timerWords(running.leftS)}")
                else -> ModuleStatus(Tone.GOOD, "Paused", "· nothing that counts is open")
            }
        }
        Module.LIMITS -> {
            val blocked = app.engine.currentlyBlockedPackages().size
            if (blocked > 0) ModuleStatus(Tone.ACTIVE, "$blocked blocked", "now")
            else ModuleStatus(Tone.GOOD, "Nothing blocked", "right now")
        }
        Module.WEBSITES -> ModuleStatus(Tone.GOOD, "${app.focus.blockedSites.value.size} sites", "closed in browsers")
        Module.BLACK_AND_WHITE -> ModuleStatus(Tone.GOOD, "Grey", "· ${app.focus.colorApps.value.size} apps in color")
        Module.PAYMENT -> {
            val active = BankMode.activePackage(app)
            if (active != null) {
                ModuleStatus(Tone.ACTIVE, "On now", "for ${app.installed.labelOf(active)}")
            } else {
                ModuleStatus(Tone.GOOD, "${BankMode.minutesToday(app)} of 30 min", "used today")
            }
        }
        Module.PROTECTION -> {
            when {
                !accessibilityOn(app) -> ModuleStatus(Tone.BAD, "Accessibility off")
                !PactAdmin.isActive(app) -> ModuleStatus(Tone.WATCH, "On", "· uninstall allowed")
                else -> ModuleStatus(Tone.GOOD, "On", "· can't be uninstalled")
            }
        }
        Module.HELPER -> when {
            Helper.isRunning(app) -> ModuleStatus(Tone.GOOD, "Running")
            !Helper.isPaired(app) -> ModuleStatus(Tone.BAD, "Not paired", "· pact-unlock pair")
            BankMode.isActive(app) -> ModuleStatus(Tone.ACTIVE, "Paused", "for payment mode")
            Helper.localPortOpen() -> ModuleStatus(Tone.WATCH, "Starting", "over adb port ${Helper.LOCAL_PORT}")
            !Helper.onWifi(app) -> ModuleStatus(Tone.BAD, "Waiting", "for Wi-Fi or pact-unlock helper (after a restart)")
            else -> ModuleStatus(Tone.WATCH, "Starting")
        }
        Module.HOTSPOT -> {
            val apOn = hotspotOn(app)
            when {
                apOn -> ModuleStatus(Tone.ACTIVE, "Hotspot on")
                !Helper.isRunning(app) -> ModuleStatus(Tone.WATCH, "Watching", "· helper not running")
                else -> ModuleStatus(Tone.GOOD, "Watching", "for the Mac")
            }
        }
        Module.MAC_ALERTS -> macLink(app, MacAlert.lastResult(app), "Sent", "for Instagram")
        Module.CODE_TO_MAC ->
            if (!CodeToMac.canReadTexts(app)) ModuleStatus(Tone.BAD, "No SMS permission", "· see this page")
            else macLink(app, CodeToMac.lastResult(app), "Copied", "for a code")
        Module.CALLS -> when {
            CallWatch.recording -> ModuleStatus(Tone.ACTIVE, "Recording", "this call")
            !Helper.isRunning(app) -> ModuleStatus(Tone.BAD, "Not ready", "· the helper is off, calls won't be recorded")
            else -> {
                val waiting = CallSender.waiting(app)
                ModuleStatus(Tone.GOOD, "Ready", if (waiting == 0) "· all on the Mac" else "· $waiting not on the Mac yet")
            }
        }
        Module.OUTBOX -> outbox(app)
    }

    /** From the last count the Outbox screen read; the home screen itself never calls the Mac. */
    private fun outbox(app: PactApp): ModuleStatus {
        if (!OutboxClient.configured()) return ModuleStatus(Tone.WATCH, "Not set up", "· hubUrl in pact.local.json")
        if (OutboxClient.token(app) == null) return ModuleStatus(Tone.WATCH, "Not set up", "· files/hub/token")
        val (n, at) = OutboxClient.lastCount(app)
        if (at == 0L) return ModuleStatus(Tone.GOOD, "Ready", "· open to load")
        val age = (System.currentTimeMillis() - at) / 60_000L
        val rest = if (age > 60) "to review · ${agoText(age)}" else "to review"
        return ModuleStatus(if (n > 0) Tone.WATCH else Tone.GOOD, "$n", rest)
    }

    private fun macLink(app: PactApp, last: Triple<Long, Long, String>, done: String, waitingFor: String): ModuleStatus {
        if (BuildConfig.MAC_ALERT_URL.isBlank()) return ModuleStatus(Tone.WATCH, "No Mac address", "· macAlertUrl in pact.local.json")
        if (!MacAlert.hasToken(app)) return ModuleStatus(Tone.BAD, "No token", "· files/macalert/token")
        val (ok, fail, note) = last
        val now = System.currentTimeMillis()
        return when {
            fail > ok -> ModuleStatus(Tone.WATCH, note.replaceFirstChar { it.uppercase() }, "· ${agoText((now - fail) / 60_000L)}")
            ok > 0L -> ModuleStatus(Tone.GOOD, done, agoText((now - ok) / 60_000L))
            else -> ModuleStatus(Tone.GOOD, "Waiting", waitingFor)
        }
    }

    /** The relay logs every hotspot change, whoever made it. */
    fun hotspotOn(app: PactApp): Boolean =
        Relay.tail(app, 80).lines().lastOrNull { it.contains(" hotspot is ") }?.endsWith("hotspot is on") == true

    /** "4h 11m", "35m". */
    fun short(ms: Long): String {
        val m = ms / 60_000L
        return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
    }

    fun agoText(minutes: Long): String = when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 48 * 60 -> "${minutes / 60} h ago"
        else -> "${minutes / (24 * 60)} days ago"
    }

    fun accessibilityOn(context: Context): Boolean =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().contains(context.packageName)
}
