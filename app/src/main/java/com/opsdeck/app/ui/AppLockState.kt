package com.opsdeck.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opsdeck.app.model.LockScope
import com.opsdeck.app.model.SecurityPreferences

private val PROCESS_TOKEN: String = java.util.UUID.randomUUID().toString()

/**
 * Saved state also survives the end of the process. An unlock must not: the relock comes after the first frame, and
 * the restored sheets would show over the lock screen until then.
 */
private val ThisProcessOnlySaver = Saver<MutableState<Boolean>, String>(
    save = { "$PROCESS_TOKEN ${it.value}" },
    restore = { saved -> saved.takeIf { it.startsWith(PROCESS_TOKEN) }?.let { mutableStateOf(it.endsWith("true")) } }
)

/** Whether the app is locked, and what the lock covers. The settings themselves are in [SecurityPreferences]. */
@Stable
internal class AppLockState(
    private val prefs: SecurityPreferences,
    unlocked: MutableState<Boolean>,
    unlockedOnce: MutableState<Boolean>,
    leftAt: MutableLongState
) {
    var isUnlocked by unlocked

    /** Somebody was in the app since its process started, so there are pages to keep under the lock screen. */
    var wasUnlockedInThisProcess by unlockedOnce
        private set

    /** When the app left the screen, on the clock that runs since the start of the phone. 0 while it is on the screen. */
    var leftAtMs by leftAt

    var isEnabled by mutableStateOf(prefs.isLockEnabled)
        private set
    var scope by mutableStateOf(prefs.lockScope)
        private set

    /** Changes with every new PIN and import, for everything that is read from the settings once. */
    var pinVersion by mutableIntStateOf(0)
        private set

    val needsUnlock: Boolean get() = isEnabled && !isUnlocked
    val coversOnlyServerTools: Boolean get() = isEnabled && scope == LockScope.SERVER_TOOLS

    fun onUnlocked() {
        leftAtMs = 0L
        wasUnlockedInThisProcess = true
        isUnlocked = true
    }

    /** The lock was turned on by somebody who is in the app, so it closes only when they leave it. */
    fun adoptSetting() {
        if (prefs.isLockEnabled && !isEnabled) onUnlocked()
        isEnabled = prefs.isLockEnabled
    }

    fun onPinChanged() {
        pinVersion++
        adoptSetting()
    }

    fun onImported() {
        onPinChanged()
        scope = prefs.lockScope
    }

    fun changeScope(newScope: LockScope) {
        prefs.lockScope = newScope
        scope = newScope
    }
}

@Composable
internal fun rememberAppLockState(prefs: SecurityPreferences): AppLockState {
    val unlocked = rememberSaveable(saver = ThisProcessOnlySaver) { mutableStateOf(false) }
    val unlockedOnce = rememberSaveable(saver = ThisProcessOnlySaver) { mutableStateOf(!prefs.isLockEnabled) }
    val leftAt = rememberSaveable { mutableLongStateOf(0L) }
    return remember(prefs) { AppLockState(prefs, unlocked, unlockedOnce, leftAt) }
}
