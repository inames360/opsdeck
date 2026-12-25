package com.opsdeck.app.ui.screens

import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.config.ConfigInteractiveRow
import com.opsdeck.app.ui.config.ConfigSshCredentialsCard
import com.opsdeck.app.ui.config.ConfigWorkManagerCard
import com.opsdeck.app.ui.config.ConnModeOption
import com.opsdeck.app.ui.config.SettingSwitchRow

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.AppVersion
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.ui.config.ConfigViewModel
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.work.FleetWorkScheduler
import com.opsdeck.app.work.FleetWorkUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val CONFIG_SECTION_ALL = "All"

/** Settings section that holds config import, export and the encrypted backup. */
internal const val CONFIG_SECTION_BACKUP = "Backup"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigScreen(
    modifier: Modifier = Modifier,
    isLockEnabled: Boolean = true,
    onToggleLock: (Boolean) -> Unit = {},
    onChangePinRequested: () -> Unit = {},
    onCopyText: (String, String) -> Unit = { _, _ -> },
    onCredentialsSaved: () -> Unit = {},
    onOpenDnsRequested: (() -> Unit)? = null,
    onOpenNocRequested: (() -> Unit)? = null,
    onFleetInventoryChanged: () -> Unit = {},
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    onThemeModeChange: (ThemeMode) -> Unit = {},
    liveRefreshSeconds: Int = 0,
    onLiveRefreshChange: (Int) -> Unit = {},
    sharedWorkUiState: FleetWorkUiState? = null,
    onBackupRestored: () -> Unit = {},
    initialSection: String = CONFIG_SECTION_ALL,
    configViewModel: ConfigViewModel = viewModel()
) {
    val context = LocalContext.current
    val sshSession = remember(context) { AppContainer.get(context).sshSession }
    val scope = rememberCoroutineScope()
    val errorBoundary = rememberErrorBoundary()
    val messenger = LocalAppMessenger.current
    val securityPrefs = remember(context) { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
    val configState by configViewModel.uiState.collectAsStateWithLifecycle()

    // Reuse MainScreen's WorkManager flow when provided; only open a flow subscription in standalone/test renders
    val workUiState: FleetWorkUiState = if (sharedWorkUiState != null) {
        sharedWorkUiState
    } else {
        val workFlow = remember(context) { FleetWorkScheduler.observeFleetWorkStatus(context) }
        val collected by workFlow.collectAsStateWithLifecycle(initialValue = FleetWorkUiState())
        collected
    }

    val periodicSyncEnabled = configState.periodicSyncEnabled
    val periodicIntervalMin = configState.periodicIntervalMin
    val wifiOnlySync = configState.wifiOnlySync
    val bgNotificationsEnabled = configState.bgNotificationsEnabled
    val sshIdleTimeoutMin = configState.sshIdleTimeoutMin
    val selectedConnMode = configState.selectedConnMode
    val autoLockSeconds = configState.autoLockSeconds
    val cfTokenInput = configState.cfTokenInput
    val cfZoneIdInput = configState.cfZoneIdInput
    val backupRestoreVersion = configState.backupRestoreVersion

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            messenger.notify(context, "Notification permission denied — enable it in Android Settings to receive alerts", FeedbackLevel.WARNING)
        }
    }

    var isTokenMasked by rememberSaveable { mutableStateOf(true) }
    var isZoneMasked by rememberSaveable { mutableStateOf(true) }

    fun handleRoutingModeSwitch(newMode: String, modeTitle: String) {
        configViewModel.switchRoutingMode(
            newMode = newMode,
            modeTitle = modeTitle,
            onCredentialsSaved = onCredentialsSaved,
            onNotify = { msg, level -> messenger.notify(context, msg, level) }
        )
    }

    var selectedSection by rememberSaveable(initialSection) { mutableStateOf(initialSection) }
    val configSections = remember { listOf(CONFIG_SECTION_ALL, "General", "Security & SSH", "Network & Cloud", CONFIG_SECTION_BACKUP) }
    val showGeneral = selectedSection == CONFIG_SECTION_ALL || selectedSection == "General"
    val showSecurity = selectedSection == CONFIG_SECTION_ALL || selectedSection == "Security & SSH"
    val showNetwork = selectedSection == CONFIG_SECTION_ALL || selectedSection == "Network & Cloud"
    val showBackup = selectedSection == CONFIG_SECTION_ALL || selectedSection == CONFIG_SECTION_BACKUP

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "config_quick_jump") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // Backup is the last chip: start scrolled to it when Settings opens there
                    .horizontalScroll(rememberScrollState(initial = if (initialSection == CONFIG_SECTION_BACKUP) Int.MAX_VALUE else 0)),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                configSections.forEach { label ->
                    androidx.compose.material3.FilterChip(
                        selected = selectedSection == label,
                        onClick = { selectedSection = label },
                        label = { Text(label) }
                    )
                }
            }
        }

        if (showGeneral) item(key = "appearance") {
            AppCard {
                SectionHeader(title = "Appearance & maintenance refresh", subtitle = "Theme, manual/auto refresh, and SSH idle session timeout")
                Spacer(Modifier.height(12.dp))
                Text(text = "Theme", style = MaterialTheme.typography.labelLarge, color = AppColors.textSecondary)
                Spacer(Modifier.height(6.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = themeMode == mode,
                            onClick = { onThemeModeChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size)
                        ) {
                            Text(mode.label)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(text = "Auto refresh while the app is open (Default: Off)", style = MaterialTheme.typography.labelLarge, color = AppColors.textSecondary)
                Spacer(Modifier.height(6.dp))
                val refreshOptions = listOf(
                    0 to "Off",
                    300 to "5m",
                    900 to "15m",
                    1800 to "30m",
                    3600 to "60m"
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    refreshOptions.forEachIndexed { index, (seconds, label) ->
                        SegmentedButton(
                            selected = liveRefreshSeconds == seconds,
                            onClick = { onLiveRefreshChange(seconds) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = refreshOptions.size)
                        ) {
                            Text(label)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(text = "SSH session inactivity timeout (Idle Session Monitor)", style = MaterialTheme.typography.labelLarge, color = AppColors.textSecondary)
                Spacer(Modifier.height(6.dp))
                val idleTimeoutOptions = listOf(
                    15 to "15 min",
                    30 to "30 min",
                    60 to "60 min",
                    0 to "Never"
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    idleTimeoutOptions.forEachIndexed { index, (minutes, label) ->
                        SegmentedButton(
                            selected = sshIdleTimeoutMin == minutes,
                            onClick = {
                                configViewModel.setSshIdleTimeoutMin(minutes)
                                securityPrefs.sshIdleTimeoutMinutes = minutes
                                sshSession.setIdleTimeoutMinutes(minutes)
                                messenger.notify(
                                    context,
                                    if (minutes <= 0) "SSH idle timeout disabled (Never)" else "SSH idle timeout set to $minutes min",
                                    FeedbackLevel.SUCCESS
                                )
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = idleTimeoutOptions.size)
                        ) {
                            Text(label)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Maintenance-first mode: cached telemetry is shown immediately with zero SSH traffic on launch. Pooled SSH sessions stay open across maintenance tasks and close after inactivity.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textMuted
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val closed = withContext(Dispatchers.IO) {
                                    sshSession.disconnectConnectedSessions("settings_manual_disconnect")
                                }
                                messenger.notify(
                                    context,
                                    if (closed > 0) "Closed $closed open SSH session${if (closed == 1) "" else "s"}" else "No open SSH sessions to close",
                                    FeedbackLevel.INFO
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Close open SSH", color = AppColors.textPrimary, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            onCopyText(SshConnectionManager.SERVER_SIDE_KEEPALIVE_COMMAND, "sshd keepalive command")
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Copy sshd keepalive", color = AppColors.textPrimary, fontSize = 12.sp)
                    }
                }
            }
        }

        item(key = "error_banner") {
            ErrorBoundaryBanner(controller = errorBoundary)
        }

        // WorkManager Background Fleet Sync & Live Status Card
        if (showGeneral) item(key = "workmanager_sync") {
            ConfigWorkManagerCard(
                securityPrefs = securityPrefs,
                workUiState = workUiState,
                periodicSyncEnabled = periodicSyncEnabled,
                onPeriodicSyncEnabledChange = { configViewModel.setPeriodicSyncEnabled(it) },
                periodicIntervalMin = periodicIntervalMin,
                onPeriodicIntervalMinChange = { configViewModel.setPeriodicIntervalMin(it) },
                wifiOnlySync = wifiOnlySync,
                onWifiOnlySyncChange = { configViewModel.setWifiOnlySync(it) },
                bgNotificationsEnabled = bgNotificationsEnabled,
                onBgNotificationsEnabledChange = { configViewModel.setBgNotificationsEnabled(it) },
                onRequestNotificationPermission = {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            )
        }

        if (showSecurity) item(key = "ssh_credentials") {
            ConfigSshCredentialsCard(
                securityPrefs = securityPrefs,
                cfTokenInput = cfTokenInput,
                onCfTokenChange = { configViewModel.setCfTokenInput(it) },
                cfZoneIdInput = cfZoneIdInput,
                onCfZoneIdChange = { configViewModel.setCfZoneIdInput(it) },
                isTokenMasked = isTokenMasked,
                onToggleTokenMask = { isTokenMasked = !isTokenMasked },
                isZoneMasked = isZoneMasked,
                onToggleZoneMask = { isZoneMasked = !isZoneMasked },
                errorBoundary = errorBoundary,
                onCredentialsSaved = onCredentialsSaved,
                restoreVersion = backupRestoreVersion
            )
        }

        // App Security Lock Card
        if (showSecurity) item(key = "app_lock") {
            AppCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "App security & biometric lock",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    SettingSwitchRow(
                        title = "App lock",
                        subtitle = "Require your PIN or fingerprint to open the app",
                        checked = isLockEnabled,
                        onCheckedChange = onToggleLock
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Lock after", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(0 to "Instant", 30 to "30s", 120 to "2m", 600 to "10m").forEach { (sec, label) ->
                                FilterChip(
                                    selected = autoLockSeconds == sec,
                                    onClick = {
                                        configViewModel.setAutoLockSeconds(sec)
                                        securityPrefs.autoLockTimeoutSeconds = sec
                                    },
                                    label = { Text(label, fontSize = 12.sp) }
                                )
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onChangePinRequested,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Change PIN", color = AppColors.textPrimary, fontSize = 12.sp)
                    }
                }
            }
        }

        // Connection Routing Mode Card
        if (showNetwork) item(key = "routing_mode") {
            AppCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Connection routing mode",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    // One radio group, so TalkBack reads "1 of 3" and each row as a selectable option
                    Column(modifier = Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ConnModeOption(
                            title = "Dual auto (Tailscale + public IP)",
                            subtitle = "Tries Tailscale first (3000ms), falls back to Public IP",
                            selected = selectedConnMode == "dual",
                            onSelect = { handleRoutingModeSwitch("dual", "Dual Auto") }
                        )
                        ConnModeOption(
                            title = "Public IP direct",
                            subtitle = "Connects via public IP address directly (No Tailscale required)",
                            selected = selectedConnMode == "public",
                            onSelect = { handleRoutingModeSwitch("public", "Public IP Direct") }
                        )
                        ConnModeOption(
                            title = "Tailscale only",
                            subtitle = "Enforces private 100.x.y.z Tailscale network only",
                            selected = selectedConnMode == "tailscale",
                            onSelect = { handleRoutingModeSwitch("tailscale", "Tailscale Only") }
                        )
                    }
                    Text(
                        text = "Changing the mode applies at once and closes open SSH sessions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textMuted
                    )
                }
            }
        }

        // Tools & Consoles Card (Cloudflare DNS & NOC Command Wall)
        if (showNetwork && (onOpenDnsRequested != null || onOpenNocRequested != null)) {
            item(key = "tools_consoles") {
                AppCard(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Cloudflare DNS & NOC console",
                            style = MaterialTheme.typography.titleMedium,
                            color = AppColors.textPrimary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (onOpenDnsRequested != null) {
                                Button(
                                    onClick = onOpenDnsRequested,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.accent, contentColor = AppColors.onStatus),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Icon(imageVector = Icons.Default.Dns, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Text("DNS Records", fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp))
                                }
                            }
                            if (onOpenNocRequested != null) {
                                Button(
                                    onClick = onOpenNocRequested,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.success, contentColor = AppColors.onStatus),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Icon(imageVector = Icons.Default.Language, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Text("NOC Wall", fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showSecurity) item(key = "credential_defaults") {
            AppCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Credential defaults",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    ConfigInteractiveRow(
                        label = "Admin User",
                        value = com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser,
                        onCopy = { onCopyText(com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshUser, "Admin User") }
                    )
                    ConfigInteractiveRow(
                        label = "SSH Managed Port",
                        value = com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshPort.toString(),
                        onCopy = { onCopyText(com.opsdeck.app.config.AppCatalog.current.nodes.defaultSshPort.toString(), "SSH Port") }
                    )
                    ConfigInteractiveRow(
                        label = "Cloudflare Domain",
                        value = com.opsdeck.app.config.AppCatalog.current.dnsDomain,
                        onCopy = { onCopyText(com.opsdeck.app.config.AppCatalog.current.dnsDomain, "Domain") }
                    )
                    ConfigInteractiveRow(
                        label = "Cloudflare API Token",
                        value = if (isTokenMasked) "••••••••••••••••••••••••••••••••" else cfTokenInput,
                        isMasked = isTokenMasked,
                        onToggleMask = { isTokenMasked = !isTokenMasked },
                        isSet = cfTokenInput.isNotBlank(),
                        onCopy = { onCopyText(cfTokenInput, "Cloudflare API Token") }
                    )
                    ConfigInteractiveRow(
                        label = "Cloudflare Zone ID",
                        value = if (isZoneMasked) "••••••••••••••••••••••••••••••••" else cfZoneIdInput,
                        isMasked = isZoneMasked,
                        onToggleMask = { isZoneMasked = !isZoneMasked },
                        isSet = cfZoneIdInput.isNotBlank(),
                        onCopy = { onCopyText(cfZoneIdInput, "Cloudflare Zone ID") }
                    )
                }
            }
        }

        // About Section & App Version Information Card
        if (showGeneral) item(key = "about_section") {
            AppCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(0.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "About",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "OpsDeck",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                color = AppColors.textPrimary
                            )
                            Text(
                                text = "OpsDeck — Fleet Control & NOC Platform",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textSecondary
                            )
                        }
                        StatusChip(
                            text = AppVersion.getCurrentVersion(context),
                            level = StatusLevel.OK
                        )
                    }
                    ConfigInteractiveRow(
                        label = "App Version",
                        value = AppVersion.getCurrentVersion(context),
                        onCopy = { onCopyText(AppVersion.getCurrentVersion(context), "App Version") }
                    )
                }
            }
        }

        if (showNetwork) item(key = "config_fleet_inventory") {
            com.opsdeck.app.ui.config.ConfigCloudReIpCard(reloadKey = backupRestoreVersion)

            Spacer(Modifier.height(14.dp))

            com.opsdeck.app.ui.config.ConfigTailscaleCard(reloadKey = backupRestoreVersion)

            Spacer(Modifier.height(14.dp))

            com.opsdeck.app.ui.config.ConfigFleetInventoryCard(
                onFleetChanged = onFleetInventoryChanged,
                reloadKey = backupRestoreVersion
            )
        }

        if (showBackup) item(key = "config_encrypted_backup") {
            val onConfigRestored: () -> Unit = {
                    configViewModel.reloadFromPrefsAfterRestore()
                    ThemeMode.entries.find { it.name.equals(securityPrefs.themeMode, ignoreCase = true) }?.let { onThemeModeChange(it) }
                    onBackupRestored()
                    onCredentialsSaved()
                    // Reload fleet nodes so restored custom hosts show up
                    onFleetInventoryChanged()
                }
            androidx.compose.foundation.layout.Column {
                com.opsdeck.app.ui.config.ConfigExportImportCard(onImported = onConfigRestored)
            }
        }

        if (showGeneral || showBackup) item(key = "config_app_error_log") {
            com.opsdeck.app.ui.components.SafeLogWarningsCard()
        }
    }
}
