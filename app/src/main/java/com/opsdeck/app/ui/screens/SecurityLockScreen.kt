package com.opsdeck.app.ui.screens

import kotlinx.coroutines.launch
import android.content.Context
import android.os.SystemClock
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.ui.components.BiometricPromptHelper
import kotlinx.coroutines.delay
import com.opsdeck.app.ui.theme.AppColors

/** Opens Android's screen lock settings; falls back to the general security page on devices without the first. */
private fun openScreenLockSettings(context: Context) {
    val intents = listOf(
        android.content.Intent(android.app.admin.DevicePolicyManager.ACTION_SET_NEW_PASSWORD),
        android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)
    )
    for (intent in intents) {
        if (context !is android.app.Activity) intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            return
        } catch (e: android.content.ActivityNotFoundException) {
            SafeLog.d("SecurityLockScreen", "no settings activity: ${e.javaClass.simpleName}")
        }
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

@Composable
fun SecurityLockScreen(
    correctPin: String = "1234",
    expectedPinLength: Int? = null,
    onVerifyPin: ((String) -> Boolean)? = null,
    pinUnavailable: Boolean? = null,
    /** Test seam: overrides whether biometrics or a screen lock can unlock the device. */
    deviceAuthAvailableOverride: Boolean? = null,
    onUnlockSuccess: () -> Unit
) {
    val context = LocalContext.current
    val securityPrefs = remember(context) { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
    // Fail closed: a custom PIN whose hash/length can't be read never falls back to the default PIN
    val pinDataUnavailable = remember(context, pinUnavailable) {
        pinUnavailable ?: (onVerifyPin != null &&
            securityPrefs.pinState == com.opsdeck.app.model.SecurityPreferences.PinState.UNAVAILABLE)
    }
    val targetPinLength = (expectedPinLength ?: if (onVerifyPin != null) securityPrefs.pinLength else correctPin.length).coerceIn(4, 8)
    val currentOnUnlockSuccess by rememberUpdatedState(onUnlockSuccess)
    var enteredPin by remember { mutableStateOf("") }
    var isError by rememberSaveable { mutableStateOf(false) }
    var statusMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var failedAttempts by remember { mutableIntStateOf(securityPrefs.pinFailedAttempts) }
    // On the time since the phone started: the user of the phone can change its clock
    var lockoutUntilMs by remember {
        mutableLongStateOf(securityPrefs.pinLockoutUntilMs.let { if (it > 0L) it - System.currentTimeMillis() + SystemClock.elapsedRealtime() else 0L })
    }
    var lockoutRemainingSec by remember {
        mutableIntStateOf(
            ((securityPrefs.pinLockoutUntilMs - System.currentTimeMillis() + 999L) / 1000L)
                .toInt()
                .coerceAtLeast(0)
        )
    }

    val lockoutLifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lockoutUntilMs, lockoutLifecycleOwner) {
        if (lockoutUntilMs <= SystemClock.elapsedRealtime()) {
            lockoutRemainingSec = 0
            return@LaunchedEffect
        }
        lockoutLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val remMs = lockoutUntilMs - SystemClock.elapsedRealtime()
                if (remMs <= 0L) {
                    lockoutRemainingSec = 0
                    break
                }
                lockoutRemainingSec = ((remMs + 999L) / 1000L).toInt()
                delay(remMs.coerceAtMost(1_000L))
            }
        }
    }

    // Bumped on every resume, so a screen lock set up in Android settings is seen without restarting the app
    var deviceAuthCheck by remember { mutableIntStateOf(0) }
    // Only offer the fingerprint key (and mention it) when the device can actually use it
    val biometricAvailable = remember(context, pinDataUnavailable, deviceAuthCheck) {
        deviceAuthAvailableOverride ?: if (pinDataUnavailable) BiometricPromptHelper.isDeviceAuthAvailable(context) else BiometricPromptHelper.isBiometricAvailable(context)
    }

    fun triggerBiometrics(userInitiated: Boolean) {
        val fragmentActivity = context.findFragmentActivity()
        val available = deviceAuthAvailableOverride ?: if (pinDataUnavailable) BiometricPromptHelper.isDeviceAuthAvailable(context)
        else BiometricPromptHelper.isBiometricAvailable(context)
        if (fragmentActivity != null && available) {
            BiometricPromptHelper.showBiometricPrompt(
                activity = fragmentActivity,
                onSuccess = {
                    securityPrefs.resetPinLockout()
                    currentOnUnlockSuccess()
                },
                onError = { err -> statusMessage = err },
                allowDeviceCredential = pinDataUnavailable
            )
        } else if (userInitiated) {
            statusMessage = if (pinDataUnavailable) PIN_UNAVAILABLE_NO_DEVICE_AUTH
            else "No fingerprint or face unlock is set up on this device. Use your PIN."
        }
    }

    // Auto-prompt Biometrics once the activity is resumed: the lock can engage while the app is in the background,
    // and a prompt requested then is dropped by BiometricPrompt
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        lifecycleOwner.lifecycle.withResumed {
            if (lockoutUntilMs <= SystemClock.elapsedRealtime()) triggerBiometrics(userInitiated = false)
        }
    }

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                enteredPin = ""
            }
            if (event == Lifecycle.Event.ON_RESUME) deviceAuthCheck++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // PBKDF2 (120k iterations) must not run on the UI thread: verify on Default, ignore keys while verifying
    val verifyScope = androidx.compose.runtime.rememberCoroutineScope()
    var isVerifying by remember { mutableStateOf(false) }

    fun handleKeyPress(key: String) {
        if (isVerifying || pinDataUnavailable) return
        if (SystemClock.elapsedRealtime() < lockoutUntilMs || lockoutRemainingSec > 0) return
        if (enteredPin.length < targetPinLength) {
            enteredPin += key
            isError = false
            if (enteredPin.length == targetPinLength) {
                val candidate = enteredPin
                isVerifying = true
                verifyScope.launch {
                val pinAccepted = try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        onVerifyPin?.invoke(candidate) ?: (candidate == correctPin)
                    }
                } finally {
                    isVerifying = false
                }
                if (pinAccepted) {
                    securityPrefs.resetPinLockout()
                    failedAttempts = 0
                    lockoutUntilMs = 0L
                    currentOnUnlockSuccess()
                } else {
                    val nextFails = failedAttempts + 1
                    failedAttempts = nextFails
                    securityPrefs.pinFailedAttempts = nextFails
                    val cooldownMs = com.opsdeck.app.model.SecurityPreferences.computePinLockoutDurationMs(nextFails)
                    if (cooldownMs > 0L) {
                        lockoutUntilMs = SystemClock.elapsedRealtime() + cooldownMs
                        securityPrefs.pinLockoutUntilMs = System.currentTimeMillis() + cooldownMs
                    }
                    isError = true
                    statusMessage = null
                    enteredPin = ""
                }
                }
            }
        }
    }

    fun handleBackspace() {
        if (enteredPin.isNotEmpty()) {
            enteredPin = enteredPin.dropLast(1)
            isError = false
        }
    }

    val header: @Composable () -> Unit = {
        LockHeader(
            isError = isError,
            message = when {
                pinDataUnavailable -> if (biometricAvailable) PIN_UNAVAILABLE_MESSAGE else PIN_UNAVAILABLE_NO_DEVICE_AUTH
                lockoutRemainingSec > 0 -> "Too many failed attempts · Try again in ${lockoutRemainingSec}s"
                isError -> if (failedAttempts < 5) "Incorrect PIN ($failedAttempts/5 attempts)" else "Incorrect PIN ($failedAttempts failed attempts)"
                statusMessage != null -> statusMessage.orEmpty()
                biometricAvailable -> "Enter your $targetPinLength-digit PIN or use your fingerprint"
                else -> "Enter your $targetPinLength-digit PIN"
            },
            digitsEntered = enteredPin.length,
            pinLength = targetPinLength
        )
        // Unreadable PIN data and no screen lock: give a way out instead of a dead end
        if (pinDataUnavailable && !biometricAvailable) {
            TextButton(
                onClick = { openScreenLockSettings(context) },
                modifier = Modifier.padding(top = 12.dp)
            ) { Text(OPEN_SCREEN_LOCK_SETTINGS_LABEL, color = AppColors.primary) }
        }
    }
    val keypad: @Composable () -> Unit = {
        Keypad(
            onDigit = { handleKeyPress(it) },
            onBackspace = { handleBackspace() },
            onBiometric = if (biometricAvailable) {
                { triggerBiometrics(userInitiated = true) }
            } else null,
            digitsEnabled = lockoutRemainingSec == 0 && !isVerifying && !pinDataUnavailable
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.background)
    ) {
        val landscape = maxWidth > maxHeight && maxHeight < 560.dp
        if (landscape) {
            // Side by side so neither the prompt nor the keypad needs scrolling in landscape
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { header() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center
                ) { keypad() }
            }
        } else {
            // verticalScroll keeps the full-screen minimum height, so Arrangement.Center still centres when it fits
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                header()
                Spacer(modifier = Modifier.height(40.dp))
                keypad()
            }
        }
    }
}

@Composable
private fun LockHeader(isError: Boolean, message: String, digitsEntered: Int, pinLength: Int = 4) {
    val dotSize = if (pinLength > 4) 14.dp else 16.dp
    val dotSpacing = if (pinLength > 4) 10.dp else 16.dp
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = CircleShape, color = AppColors.surface, modifier = Modifier.size(72.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = if (isError) AppColors.danger else AppColors.primary,
                    modifier = Modifier.size(36.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(text = "OpsDeck is locked", style = MaterialTheme.typography.titleLarge, color = AppColors.textPrimary)
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isError) AppColors.danger else AppColors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 4.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        Spacer(modifier = Modifier.height(28.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(dotSpacing),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription = "$digitsEntered of $pinLength digits entered"
            }
        ) {
            for (i in 0 until pinLength) {
                val filled = i < digitsEntered
                Box(
                    modifier = Modifier
                        .size(dotSize)
                        .background(
                            color = when {
                                isError -> AppColors.danger
                                filled -> AppColors.primary
                                else -> AppColors.surface
                            },
                            shape = CircleShape
                        )
                        .border(width = 1.dp, color = if (isError) AppColors.danger else AppColors.primary, shape = CircleShape)
                )
            }
        }
    }
}

@Composable
private fun Keypad(onDigit: (String) -> Unit, onBackspace: () -> Unit, onBiometric: (() -> Unit)?, digitsEnabled: Boolean) {
    val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("fp", "0", "del"))
    Column(
        modifier = Modifier.widthIn(max = 320.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        rows.forEach { row ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                row.forEach { key ->
                    when (key) {
                        "fp" -> if (onBiometric != null) {
                            KeypadKey(onClick = onBiometric, description = "Unlock with fingerprint") {
                                Icon(imageVector = Icons.Default.Fingerprint, contentDescription = null, tint = AppColors.success)
                            }
                        } else {
                            Spacer(Modifier.size(72.dp))
                        }
                        "del" -> KeypadKey(onClick = onBackspace, description = "Delete last digit") {
                            Icon(imageVector = Icons.AutoMirrored.Filled.Backspace, contentDescription = null, tint = AppColors.textSecondary)
                        }
                        else -> KeypadKey(onClick = { onDigit(key) }, description = key, enabled = digitsEnabled) {
                            Text(text = key, style = MaterialTheme.typography.titleLarge, color = AppColors.textPrimary, fontSize = 24.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeypadKey(onClick: () -> Unit, description: String, enabled: Boolean = true, content: @Composable () -> Unit) {
    // Digits are disabled (dimmed, announced as disabled) during a lockout instead of silently ignoring taps
    Box(
        modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(AppColors.surface)
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

internal const val PIN_UNAVAILABLE_MESSAGE =
    "PIN data unavailable: unlock with biometrics or your screen lock, then set a new PIN"
internal const val PIN_UNAVAILABLE_NO_DEVICE_AUTH =
    "PIN data unavailable and no biometrics or screen lock is set up on this device. Set up a screen lock, then come back here to unlock."
internal const val OPEN_SCREEN_LOCK_SETTINGS_LABEL = "Set up screen lock"
