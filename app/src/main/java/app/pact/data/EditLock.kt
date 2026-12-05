package app.pact.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Settings used to be read-only unless the Mac unlocked them over USB. Since 2026-12-05
 * everything is edited on the phone, so this always says unlocked. Kept so callers and
 * `pact-unlock` keep working.
 */
@Suppress("UNUSED_PARAMETER")
class EditLock(context: Context, scope: CoroutineScope) {
    private val _unlocked = MutableStateFlow(true)
    val unlocked: StateFlow<Boolean> = _unlocked

    fun isUnlocked(): Boolean = true

    fun remainingMs(): Long = 0L

    fun unlock(minutes: Int) = Unit

    fun lock() = Unit

    companion object {
        const val MAX_MINUTES = 60
    }
}
