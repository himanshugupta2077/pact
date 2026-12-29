package app.pact

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.pact.calls.CallWatch
import app.pact.calls.RecorderApp
import app.pact.data.EditLock
import app.pact.data.FocusStore
import app.pact.data.GroupRepository
import app.pact.data.InstalledApps
import app.pact.data.NotificationStore
import app.pact.data.OverlayExclusionStore
import app.pact.data.PactDatabase
import app.pact.data.PopupExclusionStore
import app.pact.data.RuleRepository
import app.pact.data.UsageRepository
import app.pact.enforce.BankMode
import app.pact.enforce.KillSwitch
import app.pact.enforce.MediaSilencer
import app.pact.enforce.SecureSettings
import app.pact.engine.RuleEngine
import app.pact.helper.Helper
import app.pact.hotspot.RelayService
import app.pact.life.DateBook
import app.pact.life.DateReminders
import app.pact.life.DateSync
import app.pact.life.FinanceStore
import app.pact.life.FinanceSync
import app.pact.modules.Module
import app.pact.modules.Modules
import app.pact.ship.AllDevices
import app.pact.ship.ClaudeUsage
import app.pact.ship.MacStatus
import app.pact.ship.PhoneShip
import app.pact.timers.DayTimers
import app.pact.util.hasUsageAccess
import app.pact.widget.ClaudeWidget
import app.pact.widget.MacWidget
import app.pact.widget.PactWidget
import app.pact.widget.ScreenWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

open class PactApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val db by lazy { PactDatabase.create(this) }
    val exclusions by lazy { OverlayExclusionStore(this) }
    val popups by lazy { PopupExclusionStore(this) }
    val lock by lazy { EditLock(this, scope) }
    val rules by lazy { RuleRepository(db.appRuleDao(), lock) }
    val groups by lazy { GroupRepository(db.appGroupDao(), lock) }
    val usage by lazy {
        UsageRepository(this).also {
            it.exclusions = exclusions
            it.popups = popups
        }
    }
    val installed by lazy { InstalledApps(this) }
    val notifications by lazy { NotificationStore(this) }
    val engine by lazy {
        RuleEngine(this, usage, installed, exclusions, popups).also { it.limitsOn = modules.isOn(Module.LIMITS) }
    }
    val media by lazy { MediaSilencer(this) }
    val focus by lazy { FocusStore(this, lock) }
    val modules by lazy { Modules(this, lock, focus, modulesOffByDefault) }

    /** The dashboard's important dates. A change sets the reminders again and is copied to the server soon after. */
    val dates by lazy {
        DateBook(java.io.File(filesDir, "life/dates.json")) { ids ->
            DateSync.changed(this)
            scope.launch { runCatching { DateReminders.arm(this@PactApp, ids) } }
            dateKick.trySend(Unit)
        }
    }
    /** The finance cube's numbers, as last fetched from the server. */
    val finance by lazy { FinanceStore(java.io.File(filesDir, "life/finance.json")) }

    private val dateKick = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /** The tablet build has no hotspot to share and no Mac to serve. */
    protected open val modulesOffByDefault: Set<Module> = emptySet()

    override fun onCreate() {
        super.onCreate()
        // TLS 1.3 key export for wireless-debugging pairing (helper module).
        java.security.Security.insertProviderAt(org.conscrypt.Conscrypt.newProvider(), 1)
        // Leftover from the removed override feature: drops any saved grant.
        deleteSharedPreferences("pact_overrides")
        instance = this
        usage.exclusions = exclusions
        usage.popups = popups
        scope.launch {
            modules.state.collect { state ->
                engine.limitsOn = state[Module.LIMITS] == true
                if (state[Module.BLACK_AND_WHITE] != true) SecureSettings.setGrayscale(this@PactApp, false)
                applyServices(state)
            }
        }
        scope.launch {
            rules.observeAll().collect { engine.replaceRules(it) }
        }
        scope.launch {
            groups.observeAll().collect { engine.replaceGroups(it.map { group -> group.toRule() }) }
        }
        scope.launch {
            runCatching { installed.userApps() }
            if (hasUsageAccess(this@PactApp)) {
                runCatching { usage.prefetchCurrentWeek() }
            }
        }
        scope.launch {
            while (isActive) {
                if (hasUsageAccess(this@PactApp)) {
                    runCatching { engine.refreshUsage(force = true) }
                }
                delay(4_000)
            }
        }
        // The 5-minute upload loop stalls while the phone sleeps, so redraw the widget at unlock.
        registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    scope.launch {
                        runCatching {
                            ScreenWidget.updateAll(this@PactApp)
                            ScreenWidget.refreshIfStale(this@PactApp)
                        }
                        runCatching {
                            ClaudeWidget.updateAll(this@PactApp)
                            ClaudeWidget.refreshIfStale(this@PactApp)
                        }
                        runCatching {
                            MacWidget.updateAll(this@PactApp)
                            MacWidget.refreshIfStale(this@PactApp)
                        }
                        // Redraw first so old media greys at once, then ask the Mac.
                        runCatching {
                            PactWidget.updateAll(this@PactApp)
                            PactWidget.refreshIfStale(this@PactApp)
                        }
                    }
                }
            },
            IntentFilter(Intent.ACTION_USER_PRESENT),
        )
        // A payment-app session left over from a crash or reboot: nothing is watching it now.
        BankMode.restore(this, "Pact restarted")
        scope.launch { BankMode.watch(this@PactApp) }
        // Its time may have run out while Pact wasn't running (a reboot, a killed process).
        KillSwitch.releaseIfDue(this)
        scope.launch { KillSwitch.watch(this@PactApp) }
        scope.launch { runCatching { PaymentLaunchActivity.publishShortcuts(this@PactApp) } }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                scope.launch { holdSettings() }
            }
        }
        for (uri in SecureSettings.WATCHED) contentResolver.registerContentObserver(uri, false, observer)
        scope.launch {
            while (isActive) {
                if (BankMode.isActive(this@PactApp) && BankMode.isStale(this@PactApp)) {
                    BankMode.restore(this@PactApp, "stale")
                }
                holdSettings()
                delay(15_000)
            }
        }
        startUploader()
        startHelperWatch()
        scope.launch {
            // Alarms don't survive a reboot or an update, and a reminder may have come due while Pact wasn't running.
            runCatching { DateReminders.arm(this@PactApp) }
            while (isActive) {
                runCatching { DateSync.run(this@PactApp) }
                runCatching { FinanceSync.run(this@PactApp) }
                // After a change, wait until the typing has stopped. Otherwise look again now and then: the Mac may have left dates.
                if (kotlinx.coroutines.withTimeoutOrNull(15 * 60_000L) { dateKick.receive() } != null) delay(20_000)
            }
        }
        scope.launch { CallWatch.watch(this@PactApp) }
        scope.launch { DayTimers.watch(this@PactApp) }
    }

    /** Hotspot needs a foreground service; the helper is stopped when its module goes off. */
    private fun applyServices(state: Map<Module, Boolean>) {
        val relay = Intent(this, RelayService::class.java)
        if (state[Module.HOTSPOT] == true) {
            runCatching { startForegroundService(relay) }
                .onFailure { Log.w("Pact", "hotspot relay not started: ${it.message}") }
        } else {
            stopService(relay)
        }
        if (state[Module.CALLS] != true) scope.launch { RecorderApp.stop(this@PactApp) }
        if (state[Module.HELPER] != true) scope.launch { Helper.stop(this@PactApp) }
    }

    private val helperKick = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private fun inCall(): Boolean = CallWatch.recording ||
        getSystemService(android.media.AudioManager::class.java)?.mode != android.media.AudioManager.MODE_NORMAL

    /** Ask for a helper start soon (Wi-Fi joined, payment mode ended, a hotspot request). */
    fun kickHelper(reason: String) {
        helperKick.trySend(reason)
    }

    /**
     * Keeps the helper running: at start, when Wi-Fi comes up, after payment mode, and every
     * 5 minutes. A start needs Wi-Fi; without it this waits quietly.
     */
    private fun startHelperWatch() {
        getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) kickHelper("Wi-Fi joined")
                }
            },
        )
        scope.launch {
            // An update ends the old helper; without this the next one waited 5 minutes.
            delay(5_000)
            helperKick.trySend("Pact started")
            while (isActive) {
                kotlinx.coroutines.withTimeoutOrNull(5 * 60_000L) { helperKick.receive() }
                    .let { reason ->
                        if (!modules.isOn(Module.HELPER)) return@let
                        // Give Wi-Fi or adb a moment to settle after the event.
                        if (reason != null) delay(3_000)
                        runCatching { Helper.ensureRunning(this@PactApp, reason ?: "check") }
                        if (modules.isOn(Module.CALLS)) runCatching { RecorderApp.ensureReady(this@PactApp, ::inCall) }
                    }
            }
        }
    }

    protected open fun startUploader() {
        scope.launch {
            while (isActive) {
                if (modules.isOn(Module.SCREEN_TIME)) {
                    runCatching { PhoneShip(this@PactApp).uploadToday() }
                        .onFailure { Log.w("PactShip", "upload failed: ${it.message}") }
                    runCatching { AllDevices.refresh(this@PactApp) }
                }
                // Claude usage comes from the Mac, so it does not wait on the screen-time module.
                if (ClaudeWidget.isPlaced(this@PactApp)) runCatching { ClaudeUsage.refresh(this@PactApp) }
                if (MacWidget.isPlaced(this@PactApp) || PactWidget.isPlaced(this@PactApp)) runCatching { MacStatus.refresh(this@PactApp) }
                if (PactWidget.isPlaced(this@PactApp)) runCatching { PactWidget.refreshIfStale(this@PactApp) }
                if (modules.isOn(Module.MAC_ALERTS)) app.pact.macalert.MacAlert.flush(this@PactApp)
                if (modules.isOn(Module.CALLS)) app.pact.calls.CallSender.kick(this@PactApp)
                delay(5 * 60 * 1000L)
            }
        }
    }

    /** Puts back what a person could switch off to get around Pact. */
    @Synchronized
    fun holdSettings() {
        KillSwitch.releaseIfDue(this)
        val killed = KillSwitch.isOn(this)
        if (!BankMode.isActive(this) && !killed && SecureSettings.ensureAccessibility(this)) {
            Log.i("Pact", "accessibility service was off; turned it back on")
        }
        if (!modules.isOn(Module.PROTECTION) || !modules.isOn(Module.LIMITS)) return
        // Payment apps don't mind automatic time, so it stays on through the payment switch too.
        if (SecureSettings.keepAutomaticTime(this)) {
            Log.i("Pact", "turned automatic date and time back on")
        }
        // Guards the limits against on-phone adb. Pact's own helper start is let through, and so
        // is the Mac while it has settings unlocked (pairing the helper needs wireless debugging).
        if (!killed && !lock.isUnlocked() && !Helper.starting && SecureSettings.disableWirelessDebugging(this)) {
            Log.i("Pact", "turned wireless debugging off")
        }
    }

    companion object {
        lateinit var instance: PactApp
            private set
    }
}
