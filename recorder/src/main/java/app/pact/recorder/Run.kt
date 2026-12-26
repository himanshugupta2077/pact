package app.pact.recorder

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Bundle

/**
 * How this app gets to hear a call. `am instrument`, run by Pact's helper, makes Android itself
 * start the process, so it isn't one of adb's and lives on when USB debugging goes off. It borrows
 * three audio permissions from the shell user and keeps them for as long as it runs, which is why
 * it never finishes. Starting it again ends the running one: Pact does so only when it isn't ready.
 */
class Run : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        state = try {
            // Without accessibility: payment apps look for that.
            getUiAutomation(UiAutomation.FLAG_DONT_USE_ACCESSIBILITY).adoptShellPermissionIdentity(*BORROWED)
            "ready"
        } catch (e: Throwable) {
            "no permissions: $e"
        }
    }

    companion object {
        val BORROWED = arrayOf(
            "android.permission.CAPTURE_AUDIO_OUTPUT",
            "android.permission.CAPTURE_VOICE_COMMUNICATION_OUTPUT",
            "android.permission.MODIFY_AUDIO_ROUTING",
        )

        /** "ready", or why not. A process started any other way can't record a call. */
        @Volatile var state = "not started by the helper"
            private set
    }
}
