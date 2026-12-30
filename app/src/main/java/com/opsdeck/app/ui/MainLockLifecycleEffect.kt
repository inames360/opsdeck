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
import com.opsdeck.app.ui.components.findHostActivity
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
    lock: AppLockState,
    onTriggerLiveFleetProbe: () -> Unit
) {
    // Android 13+ silently drops worker alert notifications unless POST_NOTIFICATIONS is granted at runtime
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    var notificationPermissionAsked by rememberSaveable { mutableStateOf(false) }

    // An import, which changes the version too, may have turned the background checks on
    LaunchedEffect(lock.needsUnlock, lock.pinVersion) {
        if (!lock.needsUnlock) {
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
    LaunchedEffect(liveRefreshSeconds, lock.needsUnlock) {
        if (liveRefreshSeconds <= 0 || lock.needsUnlock) return@LaunchedEffect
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

    DisposableEffect(lifecycleOwner, lock) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // A configuration change (locale, font scale, density) recreates the activity: that is not the
                // user leaving, so it must not background the PTY heartbeat, drop sessions or lock the app.
                Lifecycle.Event.ON_STOP -> if (context.findHostActivity()?.isChangingConfigurations != true) {
                    sshSession.onAppBackgrounded()
                    scope.launch(Dispatchers.IO) {
                        FleetMetricsHistory.flush(context)
                    }
                    if (lock.isEnabled && lock.isUnlocked) {
                        val graceSec = securityPrefs.autoLockTimeoutSeconds
                        if (graceSec <= 0) {
                            lock.isUnlocked = false
                        } else {
                            lock.leftAtMs = SystemClock.elapsedRealtime()
                        }
                    }
                }
                Lifecycle.Event.ON_START -> {
                    scope.launch(Dispatchers.IO) {
                        sshSession.evictIdleSessions()
                    }
                    sshSession.onAppForegrounded()
                    val bgMs = lock.leftAtMs
                    if (lock.isEnabled && lock.isUnlocked && bgMs > 0L) {
                        val elapsedMs = SystemClock.elapsedRealtime() - bgMs
                        val graceMs = securityPrefs.autoLockTimeoutSeconds * 1000L
                        if (elapsedMs >= graceMs) {
                            lock.isUnlocked = false
                        }
                        lock.leftAtMs = 0L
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

internal fun effectiveForegroundRefreshDelayMs(liveRefreshSeconds: Int, isPowerSaveMode: Boolean): Long {
    val baseMs = liveRefreshSeconds.coerceAtLeast(1) * 1_000L
    return if (isPowerSaveMode) (baseMs * 2L).coerceAtLeast(60_000L) else baseMs
}
