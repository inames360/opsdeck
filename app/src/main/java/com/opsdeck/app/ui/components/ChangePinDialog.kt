package com.opsdeck.app.ui.components

import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.theme.AppColors

private enum class PinField { CURRENT, NEW, CONFIRM }

/**
 * Changes the app PIN. With [requireCurrentPin] = false it only sets a new PIN (used when enabling the lock and right
 * after an unlock while no custom PIN exists); the default PIN is never accepted as the new one.
 */
@Composable
fun ChangePinDialog(
    securityPrefs: SecurityPreferences,
    onDismiss: () -> Unit,
    onPinChanged: (String) -> Unit,
    requireCurrentPin: Boolean = true,
    title: String = "Change security PIN",
    body: String = "Enter your current PIN, then choose a new 4 to 8-digit PIN.",
    dismissLabel: String = "Cancel"
) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    var oldPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    // Errors are shown on the field they concern instead of in a toast behind the dialog
    var errorField by remember { mutableStateOf<PinField?>(null) }
    var errorText by remember { mutableStateOf("") }

    fun fail(field: PinField, message: String) {
        errorField = field
        errorText = message
    }

    // PBKDF2 (120k iterations, up to 3 times) runs off the UI thread; a second tap while working is ignored
    val pinScope = androidx.compose.runtime.rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }

    fun submit() {
        if (working) return
        val oldValue = oldPin
        val newValue = newPin
        val confirmValue = confirmPin
        working = true
        pinScope.launch {
            try {
                if (!requireCurrentPin) {
                    when {
                        newValue.length !in 4..8 -> fail(PinField.NEW, "PIN must be 4 to 8 digits")
                        newValue == SecurityPreferences.DEFAULT_PIN -> fail(PinField.NEW, "Choose a PIN other than the default ${SecurityPreferences.DEFAULT_PIN}")
                        newValue != confirmValue -> fail(PinField.CONFIRM, "PINs don't match")
                        withContext(Dispatchers.Default) { securityPrefs.setNewPin(newValue) } -> {
                            securityPrefs.resetPinLockout()
                            onPinChanged(newValue)
                            messenger.notify(context, "Security PIN set", FeedbackLevel.SUCCESS)
                            onDismiss()
                        }
                        else -> fail(PinField.NEW, "Couldn't save the new PIN: the secure storage of this phone does not answer. Restart the phone and try again")
                    }
                    return@launch
                }
                val now = System.currentTimeMillis()
                if (securityPrefs.pinLockoutUntilMs > now) {
                    val remainSec = ((securityPrefs.pinLockoutUntilMs - now) / 1000).coerceAtLeast(1)
                    fail(PinField.CURRENT, "Too many failed attempts. Try again in $remainSec s.")
                    return@launch
                }
                val oldOk = withContext(Dispatchers.Default) { securityPrefs.verifyPin(oldValue) }
                when {
                    !oldOk -> {
                        val attempts = securityPrefs.pinFailedAttempts + 1
                        securityPrefs.pinFailedAttempts = attempts
                        val cooldownMs = SecurityPreferences.computePinLockoutDurationMs(attempts)
                        if (cooldownMs > 0L) {
                            securityPrefs.pinLockoutUntilMs = now + cooldownMs
                            fail(PinField.CURRENT, "Too many failed attempts. Locked for ${cooldownMs / 1000L}s.")
                        } else {
                            fail(PinField.CURRENT, "Current PIN is incorrect (${5 - attempts} attempts left)")
                        }
                    }
                    newValue.length !in 4..8 -> fail(PinField.NEW, "PIN must be 4 to 8 digits")
                    newValue == SecurityPreferences.DEFAULT_PIN -> fail(PinField.NEW, "Choose a PIN other than the default ${SecurityPreferences.DEFAULT_PIN}")
                    newValue != confirmValue -> fail(PinField.CONFIRM, "PINs don't match")
                    withContext(Dispatchers.Default) { securityPrefs.updatePin(oldValue, newValue) } -> {
                        securityPrefs.resetPinLockout()
                        onPinChanged(newValue)
                        messenger.notify(context, "Security PIN updated", FeedbackLevel.SUCCESS)
                        onDismiss()
                    }
                    else -> fail(PinField.NEW, "Couldn't save the new PIN: the secure storage of this phone does not answer. Restart the phone and try again")
                }
            } finally {
                working = false
            }
        }
    }

    fun currentPinReady(): Boolean = !requireCurrentPin || oldPin.length in 4..8

    @Composable
    fun PinInput(field: PinField, value: String, label: String, onValue: (String) -> Unit, imeAction: ImeAction) {
        OutlinedTextField(
            value = value,
            onValueChange = {
                if (it.length <= 8 && it.all { ch -> ch in '0'..'9' }) {
                    onValue(it)
                    if (errorField == field) errorField = null
                }
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label) },
            singleLine = true,
            isError = errorField == field,
            supportingText = if (errorField == field) {
                { Text(errorText) }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = imeAction),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (currentPinReady() && newPin.length in 4..8 && confirmPin.length in 4..8) submit()
                }
            ),
            visualTransformation = PasswordVisualTransformation()
        )
    }

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        icon = { Icon(imageVector = Icons.Default.LockReset, contentDescription = null, tint = AppColors.primary) },
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppColors.textSecondary
                )
                if (requireCurrentPin) {
                    PinInput(PinField.CURRENT, oldPin, "Current PIN", { oldPin = it }, ImeAction.Next)
                }
                PinInput(PinField.NEW, newPin, "New PIN (4–8 digits)", { newPin = it }, ImeAction.Next)
                PinInput(PinField.CONFIRM, confirmPin, "Confirm new PIN", { confirmPin = it }, ImeAction.Done)
            }
        },
        confirmButton = {
            Button(
                onClick = { submit() },
                enabled = !working && currentPinReady() && newPin.length in 4..8 && confirmPin.length in 4..8
            ) {
                Text(if (working) "Saving…" else "Save PIN")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !working) { Text(dismissLabel) }
        }
    )
}
