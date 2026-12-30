package com.opsdeck.app.ui

import androidx.compose.runtime.remember
import com.opsdeck.app.model.AppContainer
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.components.PhoneStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates foreground/background lifecycle effects for [MainScreen]:
 * runtime notification permission prompt (when periodic sync is enabled), network transport
 * handoff eviction, idle SSH timeout eviction, optional auto-refresh loop, and auto-lock timing.
 */
@Composable
internal fun MainLockLifecycleEffect(
    context: Context,
    scope: CoroutineScope,
    securityPrefs: SecurityPreferences,
    phoneStatus: PhoneStatus,
    liveRefreshSeconds: Int,
    isWorkRunning: Boolean,
    isLockEnabled: Boolean,
    isAppUnlocked: Boolean,
    lastBackgroundElapsedMs: Long,
    onUpdateUnlocked: (Boolean) -> Unit,
    onUpdateLastBackgroundElapsedMs: (Long) -> Unit,
    onTriggerLiveFleetProbe: () -> Unit,
    /** Changes when an import may have turned the background checks on. */
    settingsVersion: Int = 0
) {
    // Android 13+ silently drops worker alert notifications unless POST_NOTIFICATIONS is granted at runtime
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    var notificationPermissionAsked by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(isAppUnlocked, isLockEnabled, settingsVersion) {
        if (!isLockEnabled || isAppUnlocked) {
            if (!notificationPermissionAsked &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                securityPrefs.periodicSyncEnabled &&
                com.opsdeck.app.model.AppMode.areServerChecksAllowed(securityPrefs) &&
                securityPrefs.backgroundNotificationsEnabled &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionAsked = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val currentIsWorkRunning by rememberUpdatedState(isWorkRunning)
    val currentIsOnline by rememberUpdatedState(phoneStatus.isOnline)
    val currentOnTriggerLiveFleetProbe by rememberUpdatedState(onTriggerLiveFleetProbe)
    val currentIsLockEnabled by rememberUpdatedState(isLockEnabled)
    val currentIsAppUnlocked by rememberUpdatedState(isAppUnlocked)
    val currentLastBackgroundElapsedMs by rememberUpdatedState(lastBackgroundElapsedMs)
    val currentOnUpdateUnlocked by rememberUpdatedState(onUpdateUnlocked)
    val currentOnUpdateLastBackgroundElapsedMs by rememberUpdatedState(onUpdateLastBackgroundElapsedMs)

    LaunchedEffect(phoneStatus.networkType, phoneStatus.isOnline, phoneStatus.isVpnActive) {
        withContext(Dispatchers.IO) {
            sshSession.onTransportHandOff(phoneStatus.networkType, phoneStatus.isVpnActive)
        }
    }

    // Idle Session Monitor: sweeps while foregrounded (ON_STOP already disconnects idle background sessions and ON_START sweeps on resume).
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (sshSession.poolSummary().connectedSessions <= 0) {
                    sshSession.stateRevision.first {
                        sshSession.poolSummary().connectedSessions > 0
                    }
                }
                delay(sshSession.nextIdleCheckDelayMs())
                withContext(Dispatchers.IO) {
                    sshSession.evictIdleSessions()
                }
            }
        }
    }

    // Optional user-enabled auto-refresh (disabled by default: liveRefreshSeconds = 0); skipped while offline.
    LaunchedEffect(liveRefreshSeconds, isAppUnlocked, isLockEnabled) {
        if (liveRefreshSeconds <= 0 || (isLockEnabled && !isAppUnlocked)) return@LaunchedEffect
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(effectiveForegroundRefreshDelayMs(liveRefreshSeconds, pm?.isPowerSaveMode == true))
                if (!currentIsWorkRunning && currentIsOnline) {
                    currentOnTriggerLiveFleetProbe()
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // A configuration change (locale, font scale, density) recreates the activity: that is not the
                // user leaving, so it must not background the PTY heartbeat, drop sessions or lock the app.
                Lifecycle.Event.ON_STOP -> if (context.findHostActivity()?.isChangingConfigurations != true) {
                    sshSession.onAppBackgrounded()
                    scope.launch(Dispatchers.IO) {
                        FleetMetricsHistory.flush(context)
                        sshSession.disconnectIdleBackgroundSessions()
                    }
                    if (currentIsLockEnabled && currentIsAppUnlocked) {
                        val graceSec = securityPrefs.autoLockTimeoutSeconds
                        if (graceSec <= 0) {
                            currentOnUpdateUnlocked(false)
                        } else {
                            currentOnUpdateLastBackgroundElapsedMs(SystemClock.elapsedRealtime())
                        }
                    }
                }
                Lifecycle.Event.ON_START -> {
                    scope.launch(Dispatchers.IO) {
                        sshSession.evictIdleSessions()
                    }
                    sshSession.onAppForegrounded()
                    val bgMs = currentLastBackgroundElapsedMs
                    if (currentIsLockEnabled && currentIsAppUnlocked && bgMs > 0L) {
                        val elapsedMs = SystemClock.elapsedRealtime() - bgMs
                        val graceMs = securityPrefs.autoLockTimeoutSeconds * 1000L
                        if (elapsedMs >= graceMs) {
                            currentOnUpdateUnlocked(false)
                        }
                        currentOnUpdateLastBackgroundElapsedMs(0L)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
}

private tailrec fun Context.findHostActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

internal fun effectiveForegroundRefreshDelayMs(liveRefreshSeconds: Int, isPowerSaveMode: Boolean): Long {
    val baseMs = liveRefreshSeconds.coerceAtLeast(1) * 1_000L
    return if (isPowerSaveMode) (baseMs * 2L).coerceAtLeast(60_000L) else baseMs
}
