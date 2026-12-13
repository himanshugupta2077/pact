package app.pact.hotspot

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import app.pact.enforce.PactAccessibilityService
import app.pact.enforce.SecureSettings
import java.util.concurrent.CountDownLatch

/**
 * Fallback for when the helper can't start (mainly after a restart, before Wi-Fi or USB
 * opens adb's port): Pact's accessibility service taps the Hotspot tile in Quick Settings,
 * like a person would, also on the lock screen. Wakes the screen for a few seconds and puts
 * everything back: Quick Settings on the lock screen off again, screen locked and off.
 */
object QsTile {
    private const val LOCK_QS = "enable_lockscreen_quick_settings"
    private const val AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
    private const val AP_ENABLED = 13
    private const val AP_DISABLED = 11

    /** Blocking; call off the main thread. */
    @Synchronized
    fun set(context: Context, on: Boolean): String {
        val service = PactAccessibilityService.instance ?: return "accessibility service is off"
        val app = context.applicationContext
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
            val found = tile ?: return "Hotspot tile not found in Quick Settings"
            if (found.isChecked == on) return "tile already ${if (on) "on" else "off"}"
            if (!found.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "tapping the Hotspot tile failed"
            // The broadcast queues behind any broadcast Pact is still handling (pact-unlock's),
            // so the tile's own state counts too. The AP takes 2 to 8 s to start.
            val done = waitFor(15_000) { state.count == 0L || findTile(service)?.isChecked == on }
            return if (done) "turned ${if (on) "on" else "off"} with the Quick Settings tile" else "tapped the tile, hotspot did not turn ${if (on) "on" else "off"}"
        } catch (e: Exception) {
            return "Quick Settings fallback failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            runCatching { app.unregisterReceiver(receiver) }
            // StatusBarManager.collapsePanels is blocked for apps; this action works here.
            if (Build.VERSION.SDK_INT >= 31) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            }
            if (locked && lockQs != 1) runCatching { Settings.Secure.putInt(resolver, LOCK_QS, lockQs) }
            // Screen was off: lock it again (this also turns it off).
            if (!wasAwake && Build.VERSION.SDK_INT >= 28) {
                Thread.sleep(300)
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            }
        }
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
