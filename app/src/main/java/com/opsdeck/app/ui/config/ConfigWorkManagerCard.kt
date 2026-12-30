package com.opsdeck.app.ui.config

import androidx.compose.material.icons.filled.Close
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.SegmentedChoice
import com.opsdeck.app.ui.components.NavRow
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.work.FleetSyncBatteryPolicy
import com.opsdeck.app.work.FleetWorkScheduler
import com.opsdeck.app.work.FleetWorkUiState

/** How often the nodes really are checked: "Save battery" waits while the screen is off, see [FleetSyncBatteryPolicy]. */
internal fun backgroundCheckText(intervalMinutes: Int, savesBattery: Boolean): String {
    val every = "Every ${FleetSyncBatteryPolicy.effectiveIntervalMinutes(intervalMinutes.toLong(), savesBattery)} min"
    return if (savesBattery) "$every. About every 6 hours while the screen is off" else every
}

@Composable
internal fun BackgroundCheckPage(
    securityPrefs: SecurityPreferences,
    workUiState: FleetWorkUiState,
    periodicSyncEnabled: Boolean,
    onPeriodicSyncEnabledChange: (Boolean) -> Unit,
    periodicIntervalMin: Int,
    onPeriodicIntervalMinChange: (Int) -> Unit,
    wifiOnlySync: Boolean,
    onWifiOnlySyncChange: (Boolean) -> Unit,
    bgNotificationsEnabled: Boolean,
    onBgNotificationsEnabledChange: (Boolean) -> Unit,
    onRequestNotificationPermission: () -> Unit
) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val vpnSettingsVersion by SecurityPreferences.vpnSettingsVersion.collectAsStateWithLifecycle()
    val lowPowerBatteryMode = remember(vpnSettingsVersion) { securityPrefs.loadVpnSettings().lowPowerBatteryMode }

    // Read again on the way back from a question of Android or from its settings
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val areNotificationsBlocked = remember(lifecycleState) { !NotificationManagerCompat.from(context).areNotificationsEnabled() }

    fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            onRequestNotificationPermission()
        }
    }

    fun rescheduleNodeChecks(intervalMinutes: Int, wifiOnly: Boolean) {
        if (!periodicSyncEnabled) return
        FleetWorkScheduler.schedulePeriodicFleetSync(context = context, intervalMinutes = intervalMinutes.toLong(), requireUnmeteredWifi = wifiOnly)
    }

    val rowPadding = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
            SwitchRow(
                title = "Check nodes in the background",
                subtitle = "Also while the app is closed. Uses some battery and data.",
                checked = periodicSyncEnabled,
                modifier = rowPadding,
                onCheckedChange = { enabled ->
                    onPeriodicSyncEnabledChange(enabled)
                    if (enabled) {
                        FleetWorkScheduler.schedulePeriodicFleetSync(
                            context = context,
                            intervalMinutes = periodicIntervalMin.toLong(),
                            requireUnmeteredWifi = wifiOnlySync
                        )
                        FleetWorkScheduler.scheduleAiAndSslWork(context, requireUnmeteredWifi = wifiOnlySync)
                        messenger.notify(context, "Background checks on. ${backgroundCheckText(periodicIntervalMin, lowPowerBatteryMode)}", FeedbackLevel.SUCCESS)
                        if (bgNotificationsEnabled) askForNotifications()
                    } else {
                        FleetWorkScheduler.cancelPeriodicFleetSync(context)
                        WorkManager.getInstance(context).cancelUniqueWork(FleetWorkScheduler.UNIQUE_AI_SSL_WORK_NAME)
                        messenger.notify(context, "Background sync turned off", FeedbackLevel.SUCCESS)
                    }
                }
            )
            if (periodicSyncEnabled) {
                Column(modifier = rowPadding, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("How often", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    SegmentedChoice(
                        options = listOf(15, 30, 60, 120),
                        selected = periodicIntervalMin,
                        onSelect = { mins ->
                            onPeriodicIntervalMinChange(mins)
                            securityPrefs.periodicSyncIntervalMinutes = mins
                            rescheduleNodeChecks(mins, wifiOnlySync)
                        },
                        label = { if (it < 60) "$it min" else "${it / 60} h" },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (lowPowerBatteryMode) {
                        Text(
                            text = "\"Save battery\" is on in the VPN settings. ${backgroundCheckText(periodicIntervalMin, savesBattery = true)}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                    }
                }
                SwitchRow(
                    title = "Only on Wi-Fi",
                    subtitle = "No checks on mobile data",
                    checked = wifiOnlySync,
                    modifier = rowPadding,
                    onCheckedChange = {
                        onWifiOnlySyncChange(it)
                        securityPrefs.periodicSyncWifiOnly = it
                        rescheduleNodeChecks(periodicIntervalMin, it)
                        if (periodicSyncEnabled) FleetWorkScheduler.scheduleAiAndSslWork(context, requireUnmeteredWifi = it)
                    }
                )
            }
            // Also for a check started by hand
            SwitchRow(
                title = "Notify me",
                subtitle = if (bgNotificationsEnabled && areNotificationsBlocked) {
                    "Android blocks the notifications of OpsDeck. Allow them in the Android settings."
                } else {
                    "When a node goes offline or something is critical"
                },
                checked = bgNotificationsEnabled,
                modifier = rowPadding,
                onCheckedChange = {
                    onBgNotificationsEnabledChange(it)
                    securityPrefs.backgroundNotificationsEnabled = it
                    if (it) askForNotifications()
                }
            )
        }

        SettingsGroup(title = "Last check") {
            Column(modifier = rowPadding.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (workUiState.onlineCount != null && workUiState.totalCount != null) {
                        "${workUiState.onlineCount} of ${workUiState.totalCount} nodes online"
                    } else {
                        securityPrefs.lastWorkSyncSummary
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppColors.textPrimary
                )
                val lastCheckMs = securityPrefs.lastWorkSyncTimestamp
                if (lastCheckMs > 0L) {
                    Text(
                        text = DateUtils.formatDateTime(context, lastCheckMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                }
                if (workUiState.isWaiting) {
                    Text(
                        text = if (workUiState.runAttemptCount > 0) "The last try failed. Trying again soon." else "Waiting for a network connection",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                } else if (workUiState.isRunning || workUiState.state == WorkInfo.State.FAILED) {
                    Text(
                        text = workUiState.progressStage + if (workUiState.runAttemptCount > 0) " (attempt ${workUiState.runAttemptCount})" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (workUiState.isRunning) AppColors.textSecondary else AppColors.danger
                    )
                }
                if (workUiState.isRunning) {
                    LinearProgressIndicator(
                        progress = { (workUiState.progressPercent / 100f).coerceIn(0.05f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        strokeCap = StrokeCap.Round
                    )
                }
            }
            if (workUiState.isRunning || workUiState.isWaiting) {
                NavRow(
                    title = "Stop this check",
                    icon = Icons.Default.Close,
                    showChevron = false,
                    onClick = {
                        FleetWorkScheduler.stopRunningFleetSync(context)
                        messenger.notify(context, "Check stopped", FeedbackLevel.SUCCESS)
                    }
                )
            } else {
                NavRow(
                    title = "Check now",
                    icon = Icons.Default.Sync,
                    showChevron = false,
                    onClick = {
                        FleetWorkScheduler.triggerImmediateFleetSync(context, verifyDns = true)
                        messenger.notify(context, "Check started", FeedbackLevel.SUCCESS)
                    }
                )
            }
        }
    }
}
