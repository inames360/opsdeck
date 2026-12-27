package com.opsdeck.app.ui

import androidx.compose.runtime.Composable
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.components.ChangePinDialog

/** Why the set-a-new-PIN dialog is shown. */
internal enum class PinSetupReason {
    /** Unlocked while the lock still used the default PIN (or its PIN data was unreadable). */
    AFTER_UNLOCK,
    /** The user turned the app lock on: it only turns on once a new PIN is saved. */
    ENABLE_LOCK
}

/** After a successful unlock, ask for a new PIN unless a readable custom PIN already guards the lock. */
internal fun pinSetupAfterUnlock(state: SecurityPreferences.PinState): PinSetupReason? =
    if (state == SecurityPreferences.PinState.CUSTOM_PIN) null else PinSetupReason.AFTER_UNLOCK

/** App-lock enable / post-unlock PIN rules, kept out of the Composables so they are unit tested. */
internal object AppLockSetupFlow {
    /**
     * Settings switch: turning the lock off applies now. Turning it on applies now when a readable custom PIN
     * already exists; otherwise it asks for a new PIN first and only turns on once that PIN is saved.
     */
    fun onToggleRequested(prefs: SecurityPreferences, enable: Boolean): PinSetupReason? {
        if (enable) {
            if (prefs.pinState == SecurityPreferences.PinState.CUSTOM_PIN) {
                prefs.isLockEnabled = true
                return null
            }
            return PinSetupReason.ENABLE_LOCK
        }
        prefs.isLockEnabled = false
        return null
    }

    fun afterUnlock(prefs: SecurityPreferences): PinSetupReason? = pinSetupAfterUnlock(prefs.pinState)

    /** Servers are worth a lock. Only offered: closing the dialog leaves it off. */
    fun onServerToolsShown(prefs: SecurityPreferences): PinSetupReason? =
        if (prefs.isLockEnabled || prefs.pinState == SecurityPreferences.PinState.CUSTOM_PIN) null else PinSetupReason.ENABLE_LOCK

    /** The dialog saved a new PIN. Turns the lock on for [PinSetupReason.ENABLE_LOCK]; returns the new lock state. */
    fun onPinSet(prefs: SecurityPreferences, reason: PinSetupReason): Boolean {
        if (reason == PinSetupReason.ENABLE_LOCK && prefs.pinState == SecurityPreferences.PinState.CUSTOM_PIN) {
            prefs.isLockEnabled = true
        }
        return prefs.isLockEnabled
    }
}

@Composable
internal fun AppLockPinSetupDialog(
    securityPrefs: SecurityPreferences,
    reason: PinSetupReason,
    onDismiss: () -> Unit,
    onPinSet: () -> Unit
) {
    val enabling = reason == PinSetupReason.ENABLE_LOCK
    ChangePinDialog(
        securityPrefs = securityPrefs,
        onDismiss = onDismiss,
        onPinChanged = { onPinSet() },
        requireCurrentPin = false,
        title = if (enabling) "Set a PIN for the app lock" else "Set a new security PIN",
        body = if (enabling) {
            "Choose a 4 to 8-digit PIN other than ${SecurityPreferences.DEFAULT_PIN}. The app lock turns on once the PIN is saved."
        } else {
            "The app lock still uses the default PIN or its PIN data could not be read. Choose a new 4 to 8-digit PIN " +
                "other than ${SecurityPreferences.DEFAULT_PIN}."
        },
        dismissLabel = if (enabling) "Cancel" else "Later"
    )
}
