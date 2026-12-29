package app.pact.enforce

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import app.pact.PactApp
import app.pact.data.FocusStore
import app.pact.modules.Module
import app.pact.timers.DayTimers
import app.pact.widget.PactWidget

class PactAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var overlay: BlockOverlay
    private lateinit var media: MediaSilencer
    private lateinit var sites: SiteBlocker
    private lateinit var pill: TimeLeftPill

    private var covering: String? = null
    private var coverUsage: String? = null
    private var lastEnforceUptime = 0L
    private var lastSilenceUptime = 0L
    private var lastSettingsScanUptime = 0L
    private var hideScheduled = false
    private val busyCameras = mutableSetOf<String>()
    private val cameraCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) { busyCameras.remove(cameraId) }
        override fun onCameraUnavailable(cameraId: String) { busyCameras.add(cameraId) }
    }

    private var colorPackage: String? = null
    private var colorScreenPackage: String? = null
    private val activityClasses = HashMap<String, Boolean>()

    private val tick = object : Runnable {
        override fun run() {
            enforce(force = true)
            handler.postDelayed(this, 450L)
        }
    }

    private val hideRunnable = Runnable {
        hideScheduled = false
        covering = null
        val app = application as? PactApp
        app?.engine?.setCovering(null)
        if (::overlay.isInitialized) overlay.hide()
        val blocked = app?.engine?.currentlyBlockedPackages().orEmpty()
        media.silence(blocked, false)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        app.pact.hotspot.QsTile.restoreTimeout(this)
        overlay = BlockOverlay(this) { goHome() }
        media = (application as? PactApp)?.media ?: MediaSilencer(this)
        sites = SiteBlocker(this) { leaveToHome() }
        pill = TimeLeftPill(this)
        getSystemService(CameraManager::class.java)?.registerAvailabilityCallback(cameraCallback, handler)
        seedScreen()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (AdbPrompt.handle(this, event)) return
            noteScreen(event)
        }
        enforce(force = false)
    }

    /** Tracks whether the app in front is showing a screen kept in color, like a photo. */
    private fun noteScreen(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        if (cls in FocusStore.COLOR_SCREENS) {
            colorScreenPackage = pkg
            return
        }
        // Dialogs and menus send this event too. Only another activity of the app ends it.
        if (pkg == colorScreenPackage && isActivity(pkg, cls)) colorScreenPackage = null
    }

    /** The screen already open when the service connects, e.g. after a payment session. */
    private fun seedScreen() {
        val usm = getSystemService(UsageStatsManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val events = runCatching { usm.queryEvents(now - 30 * 60_000L, now) }.getOrNull() ?: return
        val event = UsageEvents.Event()
        var pkg: String? = null
        var cls: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (Build.VERSION.SDK_INT >= 29 && event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                pkg = event.packageName
                cls = event.className
            }
        }
        if (pkg != null && cls in FocusStore.COLOR_SCREENS) colorScreenPackage = pkg
    }

    private fun isActivity(pkg: String, cls: String): Boolean = activityClasses.getOrPut(cls) {
        runCatching { packageManager.getActivityInfo(ComponentName(pkg, cls), 0) }.isSuccess
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::overlay.isInitialized) overlay.onConfigurationChanged()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        handler.removeCallbacks(tick)
        handler.removeCallbacks(hideRunnable)
        getSystemService(CameraManager::class.java)?.unregisterAvailabilityCallback(cameraCallback)
        busyCameras.clear()
        covering = null
        (application as? PactApp)?.engine?.setCovering(null)
        if (::overlay.isInitialized) overlay.hide()
        if (::pill.isInitialized) pill.hide()
        if (::media.isInitialized) media.release()
        super.onDestroy()
    }

    private fun enforce(force: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastEnforceUptime < 80L) return
        lastEnforceUptime = now

        val app = application as? PactApp ?: return
        if (!::overlay.isInitialized) return

        // The screen is off or locked: no screen time to exclude, so stop the cover clock.
        val power = getSystemService(PowerManager::class.java)
        if (power?.isInteractive == false) {
            app.engine.setCovering(null)
            return
        }
        val top = topUserPackage()
        DayTimers.front(top)
        // Switches this service off, so nothing else runs until the payment app is left.
        if (top != null && app.modules.isOn(Module.PAYMENT) && top in app.focus.paymentApps.value &&
            BankMode.enter(this, top)
        ) {
            return
        }
        updateGrayscale(app, top)
        if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
            app.engine.setCovering(null)
            pill.hide()
            return
        }
        if (top != null && top == app.installed.launcherPackage()) PactWidget.homeShowing(this)
        if (top == SETTINGS && app.modules.isOn(Module.PROTECTION) && guardSettings(app)) return

        val popups = noteForeground(app)

        val blockedHit = when {
            top != null && app.engine.shouldBlock(top) -> top
            else -> blockedPipPackage(app)
        }

        if (blockedHit != null) {
            pill.hide()
            cancelHide()
            val first = covering != blockedHit
            covering = blockedHit
            // Pop-up time is already omitted. Covering it as well would subtract twice.
            coverUsage = if (popups != null && blockedHit in popups) null else blockedHit
            app.engine.setCovering(coverUsage)
            overlay.show(blockedHit)
            if (first) {
                lastSilenceUptime = 0L
                media.silence(app.engine.currentlyBlockedPackages(), true)
            } else {
                silenceIfDue(app, visible = true)
            }
            return
        }

        // The Websites list is closed all day; a group's sites only while the group is blocked.
        val websites = app.modules.isOn(Module.WEBSITES)
        if (covering == null && (websites || app.engine.limitsOn)) {
            sites.enforce(top) { host ->
                (if (websites) app.focus.blockedSiteFor(host) else null) ?: app.engine.blockedSite(host)
            }
        }

        val held = covering
        if (held != null) {
            if (!stillLocked(app, held)) {
                clearCover(app)
                return
            }
            val launcher = app.installed.launcherPackage()
            val movedAway = top != null &&
                top != held &&
                (top == launcher || top == packageName || !app.engine.shouldBlock(top))
            if (movedAway) {
                if (top == packageName) {
                    clearCover(app)
                    return
                }
                scheduleHide()
                return
            }
            if (packageWindowVisible(held) || top == null || isTransientPackage(top ?: "")) {
                cancelHide()
                app.engine.setCovering(coverUsage)
                overlay.show(held)
                silenceIfDue(app, visible = true)
                return
            }
            scheduleHide()
            return
        }

        if (overlay.shownPackage != null) overlay.hide()
        app.engine.setCovering(null)
        silenceIfDue(app, visible = false)
        if (app.engine.limitsOn) pill.update(top, app.engine) else pill.hide()
    }

    /**
     * Closes the Settings pages that could switch Pact off: its App info (Uninstall), device
     * admin, usage access, notification access and accessibility pages. They open while
     * the Mac has settings unlocked.
     */
    private fun guardSettings(app: PactApp): Boolean {
        if (app.lock.isUnlocked()) return false
        val now = SystemClock.uptimeMillis()
        if (now - lastSettingsScanUptime < 400L) return false
        lastSettingsScanUptime = now
        val texts = ArrayList<String>()
        for (window in windows.orEmpty()) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = window.root ?: continue
            if (root.packageName?.toString() == SETTINGS) collectText(root, texts)
        }
        val label = app.installed.labelOf(packageName)
        val toggle = texts.any { it == "Use $label" }
        val aboutPact = texts.any { it == label }
        val risky = texts.any { text -> GUARDED_PAGES.any { text.contains(it, ignoreCase = true) } }
        if (!toggle && !(aboutPact && risky)) return false
        Log.i("Pact", "closed a Settings page that switches Pact off")
        leaveToHome()
        return true
    }

    private fun collectText(node: AccessibilityNodeInfo, out: MutableList<String>) {
        if (out.size > 400) return
        node.text?.toString()?.let { out.add(it) }
        node.contentDescription?.toString()?.let { out.add(it) }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectText(child, out)
        }
    }

    /** Remote video also qualifies when our own camera is off. */
    private fun updateGrayscale(app: PactApp, top: String?) {
        if (!app.focus.grayscale.value) return
        if (top != null && top != packageName) {
            colorPackage = top
            ColourLog.frontPackage = top
        }
        // Pact itself stays in color: its status colors mean something.
        val color = top == packageName ||
            ColourPeek.isActive(this) ||
            (SecureSettings.inCall(this) &&
            (busyCameras.isNotEmpty() || whatsappVideoVisible())) ||
            colorPackage in app.focus.colorApps.value ||
            (colorScreenPackage != null && colorScreenPackage == colorPackage)
        SecureSettings.setGrayscale(this, !color)
    }

    private fun whatsappVideoVisible(): Boolean {
        return windows.orEmpty().any { window ->
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@any false
            val root = window.root ?: return@any false
            try {
                val pkg = root.packageName?.toString()
                if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return@any false
                hasRemoteVideo(root)
            } finally {
                @Suppress("DEPRECATION")
                root.recycle()
            }
        }
    }

    private fun hasRemoteVideo(node: AccessibilityNodeInfo): Boolean {
        // These are video-rendering views, not the "start video" button on audio calls.
        if (node.isVisibleToUser && node.viewIdResourceName?.substringAfter(":id/") in
            setOf("peer_video_texture_view", "peer_video_output_holder", "peer_video_output_card",
                "surface_view")) {
            return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                if (hasRemoteVideo(child)) return true
            } finally {
                @Suppress("DEPRECATION")
                child.recycle()
            }
        }
        return false
    }

    private fun stillLocked(app: PactApp, pkg: String): Boolean {
        return app.engine.shouldBlock(pkg)
    }

    private fun goHome() {
        cancelHide()
        val app = application as? PactApp
        covering = null
        app?.engine?.setCovering(null)
        if (::overlay.isInitialized) overlay.hide()
        leaveToHome()
        if (app != null && ::media.isInitialized) {
            media.silence(app.engine.currentlyBlockedPackages(), false)
        }
    }

    /**
     * Home, also when the system's own Home action is broken: its handler has been found
     * cancelled on the phone, and then the action does nothing and answers false.
     */
    private fun leaveToHome() {
        if (performGlobalAction(GLOBAL_ACTION_HOME)) return
        runCatching {
            startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { Log.w("Pact", "could not go home: ${it.message}") }
    }

    private fun clearCover(app: PactApp) {
        cancelHide()
        covering = null
        app.engine.setCovering(null)
        overlay.hide()
        media.silence(app.engine.currentlyBlockedPackages(), false)
    }

    private fun scheduleHide() {
        if (hideScheduled) return
        hideScheduled = true
        handler.postDelayed(hideRunnable, 400L)
    }

    private fun cancelHide() {
        if (!hideScheduled) return
        hideScheduled = false
        handler.removeCallbacks(hideRunnable)
    }

    private fun silenceIfDue(app: PactApp, visible: Boolean) {
        val blocked = app.engine.currentlyBlockedPackages()
        if (blocked.isEmpty()) {
            media.silence(emptySet(), false)
            return
        }
        val now = SystemClock.uptimeMillis()
        val gap = if (visible) 400L else 1_500L
        if (now - lastSilenceUptime < gap) return
        lastSilenceUptime = now
        media.silence(blocked, visible)
    }

    private fun noteForeground(app: PactApp): Set<String>? {
        val snapshot = windowSnapshot() ?: return null
        val screen = screenBounds()
        val popups = popupPackages(snapshot, screen)
        app.engine.setPopupPackages(popups)
        val main = mainPackage(snapshot, screen)
        if (main != null) app.engine.onForeground(main)
        return popups
    }

    private fun screenBounds(): Rect {
        val dm = resources.displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
    }

    private fun windowSnapshot(): List<TrackedWindow>? {
        val listed = runCatching { this.windows }.getOrNull() ?: return null
        val out = ArrayList<TrackedWindow>(listed.size)
        for (window in listed) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val pkg = packageOf(window) ?: continue
            if (pkg == packageName || isTransientPackage(pkg)) continue
            val bounds = Rect()
            window.getBoundsInScreen(bounds)
            if (bounds.width() <= 0 || bounds.height() <= 0) continue
            out.add(
                TrackedWindow(
                    packageName = pkg,
                    bounds = bounds,
                    pictureInPicture = window.isInPictureInPictureMode,
                    focused = window.isFocused,
                ),
            )
        }
        return out
    }

    private fun topUserPackage(): String? {
        val windows = windows
        if (!windows.isNullOrEmpty()) {
            for (window in windows) {
                val type = window.type
                if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                if (type == AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY) continue
                if (!window.isFocused && !window.isActive) continue
                val pkg = packageOf(window) ?: continue
                if (pkg == packageName) {
                    if (window.isFocused) return pkg
                    continue
                }
                if (isTransientPackage(pkg)) continue
                return pkg
            }
        }
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName && !isTransientPackage(pkg)) {
            return pkg
        }
        return null
    }

    private fun packageWindowVisible(pkg: String): Boolean {
        val windows = windows ?: return false
        for (window in windows) {
            val type = window.type
            if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            if (packageOf(window) == pkg) return true
        }
        return false
    }

    private fun blockedPipPackage(app: PactApp): String? {
        val windows = windows ?: return null
        for (window in windows) {
            if (!window.isInPictureInPictureMode) continue
            val pkg = packageOf(window) ?: continue
            if (app.engine.shouldBlock(pkg)) return pkg
        }
        return null
    }

    private fun packageOf(window: AccessibilityWindowInfo): String? {
        val root = window.root ?: return null
        val pkg = root.packageName?.toString()
        if (Build.VERSION.SDK_INT < 33) {
            runCatching { root.recycle() }
        }
        return pkg?.takeIf { it.isNotBlank() }
    }

    private fun isTransientPackage(pkg: String): Boolean {
        if (pkg == "android") return true
        if (pkg == "com.android.systemui") return true
        if (pkg.startsWith("com.android.systemui")) return true
        if (pkg.contains("quickstep", ignoreCase = true)) return true
        return false
    }

    companion object {
        /** The connected service, for the Quick Settings hotspot fallback. */
        @Volatile
        var instance: PactAccessibilityService? = null
            private set

        private const val SETTINGS = "com.android.settings"

        /** Text on the Settings pages that, next to Pact's name, can switch it off. */
        private val GUARDED_PAGES =
            listOf("uninstall", "force stop", "admin app", "usage data", "notification read")
    }
}
