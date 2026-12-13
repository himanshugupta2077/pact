package app.pact.hotspot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.net.wifi.WifiManager
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import app.pact.enforce.PactAccessibilityService
import app.pact.enforce.SecureSettings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Fallback for when the helper can't start (mainly after a restart, before Wi-Fi or USB
 * opens adb's port): Pact's accessibility service taps the Hotspot tile in Quick Settings,
 * like a person would, also on the lock screen. Wakes the screen for a few seconds and puts
 * everything back: Quick Settings on the lock screen off again, screen off again.
 *
 * Nothing OS quirks: an accessibility click on the lock-screen tile does nothing (a gesture
 * tap works), and the lock-screen and close-shade global actions fail. So the screen goes
 * off through a short screen timeout, set for those seconds and then restored.
 */
object QsTile {
    private const val LOCK_QS = "enable_lockscreen_quick_settings"
    private const val AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
    private const val AP_ENABLED = 13
    private const val AP_DISABLED = 11
    private const val SCREEN_TIMEOUT = Settings.System.SCREEN_OFF_TIMEOUT
    private const val PREFS = "qs_tile"
    private const val SAVED_TIMEOUT = "saved_screen_timeout"

    /** Blocking; call off the main thread. */
    @Synchronized
    fun set(context: Context, on: Boolean): String {
        val service = PactAccessibilityService.instance ?: return "accessibility service is off"
        val app = context.applicationContext
        // Repeat requests (Bluetooth, ntfy, VPS) shouldn't wake the screen to find it done.
        if (apState(app) == if (on) AP_ENABLED else AP_DISABLED) return "already ${if (on) "on" else "off"}"
        val power = app.getSystemService(PowerManager::class.java)
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        val resolver = app.contentResolver
        val wasAwake = power.isInteractive
        val locked = keyguard.isKeyguardLocked
        val lockQs = Settings.Secure.getInt(resolver, LOCK_QS, 0)
        if (locked && lockQs != 1) {
            if (!SecureSettings.canWrite(app)) return "can't open Quick Settings on the lock screen: no WRITE_SECURE_SETTINGS"
            Settings.Secure.putInt(resolver, LOCK_QS, 1)
        }

        val state = CountDownLatch(1)
        val want = if (on) AP_ENABLED else AP_DISABLED
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.getIntExtra("wifi_state", 0) == want) state.countDown()
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, IntentFilter(AP_STATE_CHANGED), Context.RECEIVER_EXPORTED)
        } else {
            app.registerReceiver(receiver, IntentFilter(AP_STATE_CHANGED))
        }
        try {
            if (!wasAwake) {
                app.startActivity(
                    Intent(app, WakeActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                    ),
                )
                if (!waitFor(3_000) { power.isInteractive }) return "screen did not wake"
                // The shade ignores the request while the lock screen is still animating in.
                Thread.sleep(1_000)
            }
            var tile: AccessibilityNodeInfo? = null
            for (attempt in 1..3) {
                // Nothing OS breaks the accessibility action for this (a cancelled PendingIntent).
                if (!statusBar(app, "expandSettingsPanel")) {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                }
                if (waitFor(1_500) { findTile(service).also { tile = it } != null }) break
            }
            if (tile == null) return "Hotspot tile not found in Quick Settings"
            // Wait for the panel to finish expanding, so the tap lands on the tile.
            val found = settled(service) ?: return "Hotspot tile not found in Quick Settings"
            if (found.isChecked == on) return "tile already ${if (on) "on" else "off"}"
            if (!tap(service, found) && !found.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return "tapping the Hotspot tile failed"
            }
            // The broadcast queues behind any broadcast Pact is still handling (pact-unlock's),
            // so the tile's own state counts too. The AP takes 2 to 8 s to start.
            val done = waitFor(15_000) { state.count == 0L || findTile(service)?.isChecked == on }
            return if (done) "turned ${if (on) "on" else "off"} with the Quick Settings tile" else "tapped the tile, hotspot did not turn ${if (on) "on" else "off"}"
        } catch (e: Exception) {
            return "Quick Settings fallback failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            runCatching { app.unregisterReceiver(receiver) }
            // StatusBarManager.collapsePanels is blocked for apps. The close-shade action is
            // missing on Nothing's lock screen, where Back closes it.
            val closed = Build.VERSION.SDK_INT >= 31 &&
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            if (!closed) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            if (locked && lockQs != 1) runCatching { Settings.Secure.putInt(resolver, LOCK_QS, lockQs) }
            if (!wasAwake) screenOff(app, power)
        }
    }

    /**
     * Screen was off: turn it off again. The lock-screen action fails on Nothing OS and
     * DevicePolicyManager.lockNow needs a policy Pact's admin doesn't have, so the screen
     * timeout drops to its minimum (about 10 s) until the screen goes off. The old value is
     * kept in prefs too, so a crash in between is undone by [restoreTimeout].
     */
    private fun screenOff(app: Context, power: PowerManager) {
        if (!SecureSettings.canWrite(app)) return
        val resolver = app.contentResolver
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = Settings.System.getInt(resolver, SCREEN_TIMEOUT, 30_000)
        prefs.edit().putInt(SAVED_TIMEOUT, old).commit()
        try {
            val locked = Build.VERSION.SDK_INT >= 28 && runCatching {
                service()?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) == true
            }.getOrDefault(false)
            if (locked && waitFor(1_000) { !power.isInteractive }) return
            Settings.System.putInt(resolver, SCREEN_TIMEOUT, 1_000)
            waitFor(20_000) { !power.isInteractive }
        } catch (_: Exception) {
        } finally {
            restoreTimeout(app)
        }
    }

    /** Puts back a screen timeout [screenOff] left lowered. */
    fun restoreTimeout(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = prefs.getInt(SAVED_TIMEOUT, -1)
        if (old <= 0 || !SecureSettings.canWrite(app)) return
        runCatching { Settings.System.putInt(app.contentResolver, SCREEN_TIMEOUT, old) }
            .onSuccess { prefs.edit().remove(SAVED_TIMEOUT).apply() }
    }

    private fun service(): PactAccessibilityService? = PactAccessibilityService.instance

    /** The tile once its bounds stop moving (the shade animates in). */
    private fun settled(service: AccessibilityService): AccessibilityNodeInfo? {
        var last: Rect? = null
        repeat(10) {
            val node = findTile(service) ?: return@repeat
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (!bounds.isEmpty && bounds == last && node.isVisibleToUser) return node
            last = bounds
            Thread.sleep(150)
        }
        return findTile(service)
    }

    /** A real tap at the tile's centre; the accessibility click is ignored on the lock screen. */
    private fun tap(service: AccessibilityService, node: AccessibilityNodeInfo): Boolean {
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        val done = CountDownLatch(1)
        var completed = false
        val sent = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(description: GestureDescription?) {
                    completed = true
                    done.countDown()
                }

                override fun onCancelled(description: GestureDescription?) {
                    done.countDown()
                }
            },
            Handler(Looper.getMainLooper()),
        )
        return sent && done.await(2, TimeUnit.SECONDS) && completed
    }

    /** The hotspot's state: the last change Pact saw, else WifiManager's hidden getter. */
    private fun apState(context: Context): Int {
        RelayService.lastApState.takeIf { it > 0 }?.let { return it }
        return runCatching {
            val wifi = context.getSystemService(WifiManager::class.java)
            wifi.javaClass.getMethod("getWifiApState").invoke(wifi) as Int
        }.onFailure { Log.w("QsTile", "getWifiApState: $it") }.getOrDefault(-1)
    }

    /** StatusBarManager's hidden calls (expandSettingsPanel is allowed); need EXPAND_STATUS_BAR. */
    private fun statusBar(context: Context, method: String): Boolean = runCatching {
        val manager = context.getSystemService("statusbar") ?: return false
        manager.javaClass.getMethod(method).invoke(manager)
        true
    }.getOrDefault(false)

    private fun waitFor(ms: Long, check: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            if (check()) return true
            Thread.sleep(150)
        }
        return false
    }

    /** The tile is a checkable Switch described as "Hotspot" in System UI's windows. */
    private fun findTile(service: AccessibilityService): AccessibilityNodeInfo? {
        for (window in service.windows.orEmpty()) {
            val root = window.root ?: continue
            if (root.packageName?.toString() != "com.android.systemui") continue
            find(root)?.let { return it }
        }
        return null
    }

    private fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val label = node.contentDescription?.toString() ?: node.text?.toString()
        if (node.isCheckable && node.isClickable && label != null &&
            (label == "Hotspot" || label.startsWith("Hotspot,"))
        ) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child)?.let { return it }
        }
        return null
    }

    /** Turns the screen on over the lock screen, then gets out of the way. */
    class WakeActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            if (Build.VERSION.SDK_INT >= 27) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            }
        }

        override fun onResume() {
            super.onResume()
            Handler(Looper.getMainLooper()).postDelayed({ finish() }, 300)
        }
    }
}
