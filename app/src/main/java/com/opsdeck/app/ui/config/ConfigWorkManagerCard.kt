package com.opsdeck.app.ui.config

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.work.FleetWorkScheduler
import com.opsdeck.app.work.FleetWorkUiState

@Composable
fun ConfigWorkManagerCard(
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

    AppCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(0.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(imageVector = Icons.Default.Sync, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Background fleet sync",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                }

                val (stateLabel, stateLevel) = when (workUiState.state) {
                    WorkInfo.State.RUNNING -> "Running" to StatusLevel.OK
                    WorkInfo.State.ENQUEUED -> "Scheduled" to StatusLevel.OK
                    WorkInfo.State.SUCCEEDED -> "Done" to StatusLevel.OK
                    WorkInfo.State.BLOCKED -> "Waiting" to StatusLevel.WARNING
                    WorkInfo.State.FAILED -> "Failed" to StatusLevel.CRITICAL
                    WorkInfo.State.CANCELLED -> "Cancelled" to StatusLevel.UNKNOWN
                    null -> "Idle" to StatusLevel.UNKNOWN
                }
                StatusChip(text = stateLabel, level = stateLevel)
            }

            SettingSwitchRow(
                title = "Periodic background sync (Default: Off)",
                subtitle = "Disabled by default to prevent background SSH traffic. When enabled, syncs every ≥15 min using pooled SSH sessions.",
                checked = periodicSyncEnabled,
                onCheckedChange = { enabled ->
                    onPeriodicSyncEnabledChange(enabled)
                    if (enabled) {
                        FleetWorkScheduler.schedulePeriodicFleetSync(
                            context = context,
                            intervalMinutes = periodicIntervalMin.toLong(),
                            requireUnmeteredWifi = wifiOnlySync
                        )
                        FleetWorkScheduler.scheduleAiAndSslWork(context, requireUnmeteredWifi = wifiOnlySync)
                        val effMin = com.opsdeck.app.work.FleetSyncBatteryPolicy.effectiveIntervalMinutes(periodicIntervalMin.toLong(), lowPowerBatteryMode)
                        val syncMsg = if (effMin != periodicIntervalMin.toLong()) "Background sync every $effMin min (Battery saver)" else "Background sync every $effMin min"
                        messenger.notify(context, syncMsg, FeedbackLevel.SUCCESS)
                    } else {
                        FleetWorkScheduler.cancelPeriodicFleetSync(context)
                        WorkManager.getInstance(context).cancelUniqueWork(FleetWorkScheduler.UNIQUE_AI_SSL_WORK_NAME)
                        messenger.notify(context, "Background sync turned off", FeedbackLevel.SUCCESS)
                    }
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Interval", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(15, 30, 60, 120).forEach { mins ->
                        FilterChip(
                            selected = periodicIntervalMin == mins,
                            onClick = {
                                onPeriodicIntervalMinChange(mins)
                                securityPrefs.periodicSyncIntervalMinutes = mins
                                if (periodicSyncEnabled) {
                                    FleetWorkScheduler.schedulePeriodicFleetSync(
                                        context = context,
                                        intervalMinutes = mins.toLong(),
                                        requireUnmeteredWifi = wifiOnlySync
                                    )
                                }
                            },
                            label = { Text("${mins}m", fontSize = 12.sp) }
                        )
                    }
                }
            }

            if (lowPowerBatteryMode && periodicIntervalMin < com.opsdeck.app.work.FleetSyncBatteryPolicy.LOW_POWER_MIN_INTERVAL_MINUTES) {
                Text(
                    text = "60 min while VPN Low-Power Mode is on (saved: ${periodicIntervalMin} min)",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Network", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = !wifiOnlySync,
                        onClick = {
                            onWifiOnlySyncChange(false)
                            securityPrefs.periodicSyncWifiOnly = false
                            if (periodicSyncEnabled) {
                                FleetWorkScheduler.schedulePeriodicFleetSync(
                                    context = context,
                                    intervalMinutes = periodicIntervalMin.toLong(),
                                    requireUnmeteredWifi = false
                                )
                                FleetWorkScheduler.scheduleAiAndSslWork(context, requireUnmeteredWifi = false)
                            }
                        },
                        label = { Text("Any network", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = wifiOnlySync,
                        onClick = {
                            onWifiOnlySyncChange(true)
                            securityPrefs.periodicSyncWifiOnly = true
                            if (periodicSyncEnabled) {
                                FleetWorkScheduler.schedulePeriodicFleetSync(
                                    context = context,
                                    intervalMinutes = periodicIntervalMin.toLong(),
                                    requireUnmeteredWifi = true
                                )
                                FleetWorkScheduler.scheduleAiAndSslWork(context, requireUnmeteredWifi = true)
                            }
                        },
                        label = { Text("Wi-Fi only", fontSize = 12.sp) }
                    )
                }
            }

            SettingSwitchRow(
                title = "Notify me about critical alerts",
                secondary = true,
                checked = bgNotificationsEnabled,
                onCheckedChange = {
                    onBgNotificationsEnabledChange(it)
                    securityPrefs.backgroundNotificationsEnabled = it
                    if (it &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        onRequestNotificationPermission()
                    }
                }
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AppColors.background, shape = RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = workUiState.progressStage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (workUiState.state == WorkInfo.State.FAILED) AppColors.danger else AppColors.textPrimary
                    )
                    if (workUiState.runAttemptCount > 0) {
                        Text(
                            text = "Attempt ${workUiState.runAttemptCount}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.warning
                        )
                    }
                }

                if (workUiState.isRunning) {
                    LinearProgressIndicator(
                        progress = { (workUiState.progressPercent / 100f).coerceIn(0.05f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = AppColors.primary,
                        trackColor = AppColors.surface,
                        strokeCap = StrokeCap.Round
                    )
                }

                val summaryLine = if (workUiState.onlineCount != null && workUiState.totalCount != null) {
                    "Last run: ${workUiState.onlineCount}/${workUiState.totalCount} online · health ${workUiState.healthScore ?: 100}% · ${workUiState.durationMs ?: 0} ms"
                } else {
                    securityPrefs.lastWorkSyncSummary
                }
                Text(text = summaryLine, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        FleetWorkScheduler.cancelAllFleetSync(context)
                        WorkManager.getInstance(context).cancelUniqueWork(FleetWorkScheduler.UNIQUE_AI_SSL_WORK_NAME)
                        onPeriodicSyncEnabledChange(false)
                        messenger.notify(context, "All background sync jobs cancelled", FeedbackLevel.SUCCESS)
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Cancel jobs", color = AppColors.textPrimary, fontSize = 12.sp)
                }
                Button(
                    onClick = {
                        FleetWorkScheduler.triggerImmediateFleetSync(context, verifyDns = true)
                        messenger.notify(context, "Background sync started", FeedbackLevel.SUCCESS)
                    },
                    enabled = !workUiState.isRunning,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.primary, contentColor = AppColors.onStatus),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = if (workUiState.isRunning) "Syncing…" else "Sync now",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}
