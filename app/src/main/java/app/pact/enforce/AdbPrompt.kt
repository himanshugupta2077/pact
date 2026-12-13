package app.pact.enforce

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.IntentFilter
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.pact.util.ModuleLog

/**
 * adb's TCP port (see Helper) listens on every interface, so anyone who can reach the phone
 * can raise "Allow USB debugging?" with their own key. With no USB cable in, that prompt can
 * only come from the network: Pact refuses it and logs it to helper.log. With a cable in it
 * is left for the person at the phone (a new Mac).
 */
object AdbPrompt {
    private const val SYSTEMUI = "com.android.systemui"

    /** True when the event was the prompt (refused or left alone). */
    fun handle(service: AccessibilityService, event: AccessibilityEvent): Boolean {
        if (event.packageName?.toString() != SYSTEMUI) return false
        // System UI shows it as a dialog activity; the event names the dialog class.
        val cls = event.className?.toString().orEmpty()
        if (cls != "android.app.Dialog" && !cls.contains("UsbDebugging")) return false
        val root = promptRoot(service, event) ?: return false
        if (usbConnected(service)) {
            ModuleLog.log(service, "helper", "adb key prompt with USB connected: left for you")
            return true
        }
        val refused = clickCancel(root)
        if (!refused) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        ModuleLog.log(service, "helper", "refused an adb key prompt from the network (no USB cable)")
        Log.i("PactAdbPrompt", "refused, cancel button ${if (refused) "tapped" else "not found, pressed back"}")
        return true
    }

    /** USB data link to a computer, not just a charger. */
    fun usbConnected(context: Context): Boolean {
        val state = context.applicationContext
            .registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))
        return state?.getBooleanExtra("connected", false) == true
    }

    /** The prompt has an "Always allow from this computer" box (AOSP id alwaysAllow). */
    private fun promptRoot(service: AccessibilityService, event: AccessibilityEvent): AccessibilityNodeInfo? {
        val roots = buildList {
            event.source?.let { add(it) }
            service.rootInActiveWindow?.let { add(it) }
            service.windows.orEmpty().forEach { w -> w.root?.let { add(it) } }
        }
        return roots.firstOrNull { root ->
            root.packageName?.toString() == SYSTEMUI &&
                (root.findAccessibilityNodeInfosByViewId("$SYSTEMUI:id/alwaysAllow").isNotEmpty() ||
                    root.findAccessibilityNodeInfosByText("Allow USB debugging").isNotEmpty())
        }
    }

    private fun clickCancel(root: AccessibilityNodeInfo): Boolean {
        val button = root.findAccessibilityNodeInfosByViewId("android:id/button2").firstOrNull()
            ?: root.findAccessibilityNodeInfosByText("Cancel").firstOrNull { it.isClickable }
            ?: return false
        return button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}
