package com.opsdeck.app.ui.screens

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.AppVersion
import com.opsdeck.app.model.LockScope
import com.opsdeck.app.model.SshConnectionManager
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ChoiceRow
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.ErrorBoundaryBanner
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SafeLogWarningsCard
import com.opsdeck.app.ui.components.SegmentedChoice
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.rememberErrorBoundary
import com.opsdeck.app.ui.config.BackgroundCheckPage
import com.opsdeck.app.ui.config.CloudflarePage
import com.opsdeck.app.ui.config.ConfigCloudReIpCard
import com.opsdeck.app.ui.config.ConfigTailscaleCard
import com.opsdeck.app.ui.config.ConfigViewModel
import com.opsdeck.app.ui.config.ExportImportPage
import com.opsdeck.app.ui.config.NodeListFileGroup
import com.opsdeck.app.ui.config.SshSignInPage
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

/** Pages of Settings. [HOME] lists what is set; every other page opens from it, and Back returns to it. */
internal enum class SettingsPage(val title: String) {
    HOME("Settings"),
    LOCK("App lock"),
    BACKGROUND("Background checks"),
    CONNECTION("Connection to nodes"),
    SSH("SSH sign-in"),
    CLOUDFLARE("Cloudflare DNS"),
    CLOUD("Oracle and Google Cloud"),
    TAILSCALE("Tailscale"),
    BACKUP("Export and import"),
    LOG("App log")
}

/** What the settings show and change about the tools for servers. */
data class ServerToolsSettings(
    val isShown: Boolean = true,
    val onShow: (Boolean) -> Unit = {},
    val keepChecks: Boolean = false,
    val onKeepChecks: (Boolean) -> Unit = {},
    val lockScope: LockScope = LockScope.APP,
    val onLockScope: (LockScope) -> Unit = {}
)

private val REFRESH_SECONDS = listOf(0, 300, 900, 1800, 3600)
private val LOCK_SECONDS = listOf(0, 30, 120, 600)
private val IDLE_MINUTES = listOf(15, 30, 60, 0)

private fun lockDelayLabel(seconds: Int) = when {
    seconds <= 0 -> "At once"
    seconds < 60 -> "$seconds s"
    else -> "${seconds / 60} min"
}

private fun connectionLabel(mode: String) = when (mode) {
    "public" -> "Public IP only"
    "tailscale" -> "Tailscale only"
    else -> "Tailscale first, then public IP"
}

@Composable
fun ConfigScreen(
    modifier: Modifier = Modifier,
    isLockEnabled: Boolean = true,
    onToggleLock: (Boolean) -> Unit = {},
    onChangePinRequested: () -> Unit = {},
    onCopyText: (String, String) -> Unit = { _, _ -> },
    onCredentialsSaved: () -> Unit = {},
    onFleetInventoryChanged: () -> Unit = {},
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    onThemeModeChange: (ThemeMode) -> Unit = {},
    liveRefreshSeconds: Int = 0,
    onLiveRefreshChange: (Int) -> Unit = {},
    serverTools: ServerToolsSettings = ServerToolsSettings(),
    onInnerPageChange: (Boolean) -> Unit = {},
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

    val selectedConnMode = configState.selectedConnMode
    val autoLockSeconds = configState.autoLockSeconds
    val backupRestoreVersion = configState.backupRestoreVersion

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            messenger.notify(context, "Notifications are off for OpsDeck. Turn them on in the Android settings.", FeedbackLevel.WARNING)
        }
    }

    fun handleRoutingModeSwitch(newMode: String, modeTitle: String) {
        configViewModel.switchRoutingMode(
            newMode = newMode,
            modeTitle = modeTitle,
            onCredentialsSaved = onCredentialsSaved,
            onNotify = { msg, level -> messenger.notify(context, msg, level) }
        )
    }

    var page by rememberSaveable(initialSection) {
        mutableStateOf(if (initialSection == CONFIG_SECTION_BACKUP) SettingsPage.BACKUP else SettingsPage.HOME)
    }
    LaunchedEffect(page) { onInnerPageChange(page != SettingsPage.HOME) }
    // Reported by the page that is open. Its text is not kept: it may be a key
    var hasUnsaved by remember(page) { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    BackHandler(enabled = page != SettingsPage.HOME) { if (hasUnsaved) confirmDiscard = true else page = SettingsPage.HOME }
    if (confirmDiscard) {
        ConfirmActionDialog(
            title = "Discard changes?",
            message = "What you entered under ${page.title} is not saved yet.",
            confirmLabel = "Discard",
            onConfirm = {
                configViewModel.setCfTokenInput(securityPrefs.cloudflareApiToken)
                configViewModel.setCfZoneIdInput(securityPrefs.cloudflareZoneId)
                page = SettingsPage.HOME
            },
            onDismiss = { confirmDiscard = false }
        )
    }
    // The list of settings keeps its place while a page is open; a page always starts at its top
    val homeListState = rememberLazyListState()
    val pageListState = key(page) { rememberLazyListState() }

    val onConfigRestored: () -> Unit = {
        configViewModel.reloadFromPrefsAfterRestore()
        ThemeMode.entries.find { it.name.equals(securityPrefs.themeMode, ignoreCase = true) }?.let { onThemeModeChange(it) }
        onBackupRestored()
        onCredentialsSaved()
        // Reload fleet nodes so restored custom hosts show up
        onFleetInventoryChanged()
    }

    LazyColumn(
        state = if (page == SettingsPage.HOME) homeListState else pageListState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (page != SettingsPage.HOME) {
            item(key = "title") {
                Text(
                    text = page.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = AppColors.textPrimary,
                    modifier = Modifier.padding(start = 4.dp).semantics { heading() }
                )
            }
        }
        if (errorBoundary.currentError != null) {
            item(key = "error_banner") { ErrorBoundaryBanner(controller = errorBoundary) }
        }

        when (page) {
            SettingsPage.HOME -> {
                item(key = "appearance") {
                    SettingsGroup(title = "Appearance") {
                        LabeledChoice("Theme") {
                            SegmentedChoice(ThemeMode.entries, themeMode, onThemeModeChange, { it.label }, Modifier.fillMaxWidth())
                        }
                    }
                }
                item(key = "server_tools") {
                    SettingsGroup(title = "Servers") {
                        SwitchRow(
                            title = "Show server tools",
                            subtitle = "Home, Nodes, Services and Tools for your own servers. Hiding them deletes nothing." +
                                if (configState.periodicSyncEnabled && serverTools.isShown && !serverTools.keepChecks) " While they are hidden, nothing is checked and no alert is sent." else "",
                            checked = serverTools.isShown,
                            onCheckedChange = serverTools.onShow,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                        if (!serverTools.isShown && configState.periodicSyncEnabled) {
                            SwitchRow(
                                title = "Keep checking in the background",
                                subtitle = if (serverTools.keepChecks) "You are still told when a server stops"
                                else "Off: nobody tells you when a server stops or a certificate runs out",
                                checked = serverTools.keepChecks,
                                onCheckedChange = serverTools.onKeepChecks,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
                if (serverTools.isShown) item(key = "refresh") {
                    val savesBattery = remember(backupRestoreVersion, page) { securityPrefs.loadVpnSettings().lowPowerBatteryMode }
                    SettingsGroup(title = "Refresh") {
                        LabeledChoice("While the app is open, every … minutes") {
                            SegmentedChoice(
                                REFRESH_SECONDS, liveRefreshSeconds, onLiveRefreshChange,
                                { if (it == 0) "Off" else "${it / 60}" }, Modifier.fillMaxWidth()
                            )
                        }
                        NavRow(
                            title = "In the background",
                            hint = if (configState.periodicSyncEnabled) {
                                "Every ${com.opsdeck.app.work.FleetSyncBatteryPolicy.effectiveIntervalMinutes(configState.periodicIntervalMin.toLong(), savesBattery)} min"
                            } else "Off",
                            icon = Icons.Default.Sync,
                            onClick = { page = SettingsPage.BACKGROUND }
                        )
                    }
                }
                item(key = "security") {
                    SettingsGroup(title = "Security") {
                        NavRow(
                            title = "App lock",
                            hint = when {
                                !isLockEnabled -> "Off"
                                serverTools.lockScope == LockScope.SERVER_TOOLS -> "On · only server tools and settings"
                                autoLockSeconds <= 0 -> "On · locks at once"
                                else -> "On · locks after ${lockDelayLabel(autoLockSeconds)}"
                            },
                            icon = Icons.Default.Lock,
                            onClick = { page = SettingsPage.LOCK }
                        )
                    }
                }
                if (serverTools.isShown) item(key = "nodes") {
                    val signIn = remember(backupRestoreVersion, page) {
                        when {
                            securityPrefs.sshPrivateKey.isNotBlank() -> "Key saved"
                            securityPrefs.sshPassword.isNotBlank() -> "Password saved"
                            securityPrefs.loadHostSshOverrides().values.any { it.hasCustomAuth } -> "Only for single nodes"
                            else -> null
                        }
                    }
                    SettingsGroup(title = "Nodes") {
                        NavRow(
                            title = "SSH sign-in",
                            hint = signIn ?: "Not set. Nodes cannot be checked without it.",
                            icon = Icons.Default.Key,
                            iconTint = if (signIn == null) AppColors.warning else AppColors.primary,
                            onClick = { page = SettingsPage.SSH }
                        )
                        NavRow(
                            title = "Connection",
                            hint = connectionLabel(selectedConnMode),
                            icon = Icons.Default.Hub,
                            onClick = { page = SettingsPage.CONNECTION }
                        )
                    }
                }
                if (serverTools.isShown) item(key = "accounts") {
                    val cloudCount = remember(backupRestoreVersion, page) {
                        val cloud = securityPrefs.loadCloudReIpSettings()
                        cloud.ociAccounts.keys.count { cloud.ociAccountForRegion(it) != null } + if (cloud.gcpAccount.isConfigured) 1 else 0
                    }
                    val hasTailscale = remember(backupRestoreVersion, page) { securityPrefs.loadTailscaleApiSettings().isConfigured }
                    val cloudflare = remember(backupRestoreVersion, page) {
                        val hasZone = securityPrefs.cloudflareZoneId.isNotBlank()
                        when {
                            securityPrefs.cloudflareApiToken.isBlank() -> if (hasZone) "API token is missing" else "Not set. DNS records are only compared."
                            hasZone -> "Token saved"
                            else -> "Zone ID is missing"
                        }
                    }
                    SettingsGroup(title = "Accounts") {
                        NavRow(
                            title = "Cloudflare DNS",
                            hint = cloudflare,
                            icon = Icons.Default.Dns,
                            onClick = { page = SettingsPage.CLOUDFLARE }
                        )
                        NavRow(
                            title = "Oracle and Google Cloud",
                            hint = when (cloudCount) {
                                0 -> "Not set. Needed to change the IP of a node."
                                1 -> "1 account saved"
                                else -> "$cloudCount accounts saved"
                            },
                            icon = Icons.Default.CloudSync,
                            onClick = { page = SettingsPage.CLOUD }
                        )
                        NavRow(
                            title = "Tailscale",
                            hint = if (hasTailscale) "Key saved. Access rules can be edited." else "Not set. Needed to edit access rules.",
                            icon = Icons.Default.Security,
                            onClick = { page = SettingsPage.TAILSCALE }
                        )
                    }
                }
                item(key = "data") {
                    val version = remember(context) { AppVersion.getCurrentVersion(context) }
                    SettingsGroup(title = "Backup and help") {
                        NavRow(
                            title = "Export and import",
                            hint = "Move your settings, or keep a copy",
                            icon = Icons.Default.SwapVert,
                            onClick = { page = SettingsPage.BACKUP }
                        )
                        NavRow(
                            title = "App log",
                            hint = "Errors of the VPN, SSH and the app",
                            icon = Icons.Default.BugReport,
                            onClick = { page = SettingsPage.LOG }
                        )
                        NavRow(
                            title = "OpsDeck $version",
                            hint = "Tap to copy the version",
                            icon = Icons.Default.Info,
                            showChevron = false,
                            onClick = { onCopyText(version, "App Version") }
                        )
                    }
                }
            }

            SettingsPage.BACKGROUND -> item(key = "background") {
                BackgroundCheckPage(
                    securityPrefs = securityPrefs,
                    workUiState = workUiState,
                    periodicSyncEnabled = configState.periodicSyncEnabled,
                    onPeriodicSyncEnabledChange = { configViewModel.setPeriodicSyncEnabled(it) },
                    periodicIntervalMin = configState.periodicIntervalMin,
                    onPeriodicIntervalMinChange = { configViewModel.setPeriodicIntervalMin(it) },
                    wifiOnlySync = configState.wifiOnlySync,
                    onWifiOnlySyncChange = { configViewModel.setWifiOnlySync(it) },
                    bgNotificationsEnabled = configState.bgNotificationsEnabled,
                    onBgNotificationsEnabledChange = { configViewModel.setBgNotificationsEnabled(it) },
                    onRequestNotificationPermission = { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                )
            }

            SettingsPage.LOCK -> item(key = "lock") {
                AppCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
                    SwitchRow(
                        title = "Lock the app",
                        subtitle = "Ask for your PIN or fingerprint",
                        checked = isLockEnabled,
                        onCheckedChange = onToggleLock,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                    if (isLockEnabled) {
                        Column(modifier = Modifier.selectableGroup()) {
                            ChoiceRow(
                                title = "The whole app",
                                subtitle = "Nothing opens without your PIN",
                                selected = serverTools.lockScope == LockScope.APP,
                                onSelect = { serverTools.onLockScope(LockScope.APP) }
                            )
                            ChoiceRow(
                                title = "Only server tools and settings",
                                subtitle = "VPN and ad blocking open for anyone who holds the phone, with the saved VPN servers",
                                selected = serverTools.lockScope == LockScope.SERVER_TOOLS,
                                onSelect = { serverTools.onLockScope(LockScope.SERVER_TOOLS) }
                            )
                        }
                        LabeledChoice("Lock after leaving the app") {
                            SegmentedChoice(
                                LOCK_SECONDS, autoLockSeconds,
                                {
                                    configViewModel.setAutoLockSeconds(it)
                                    securityPrefs.autoLockTimeoutSeconds = it
                                },
                                { lockDelayLabel(it) }, Modifier.fillMaxWidth()
                            )
                        }
                    }
                    NavRow(title = "Change PIN", icon = Icons.Default.Pin, onClick = onChangePinRequested)
                }
            }

            SettingsPage.CONNECTION -> {
                item(key = "routing") {
                    SettingsGroup(title = "How to reach your nodes") {
                        Column(modifier = Modifier.selectableGroup()) {
                            ChoiceRow(
                                title = connectionLabel("dual"),
                                subtitle = "Uses the public IP when Tailscale does not answer within 3 seconds",
                                selected = selectedConnMode == "dual",
                                onSelect = { handleRoutingModeSwitch("dual", "automatic") }
                            )
                            ChoiceRow(
                                title = connectionLabel("public"),
                                subtitle = "Works without Tailscale. Goes through the VPN while it is on",
                                selected = selectedConnMode == "public",
                                onSelect = { handleRoutingModeSwitch("public", "public IP") }
                            )
                            ChoiceRow(
                                title = connectionLabel("tailscale"),
                                subtitle = "Nothing goes over the public IP",
                                selected = selectedConnMode == "tailscale",
                                onSelect = { handleRoutingModeSwitch("tailscale", "Tailscale") }
                            )
                        }
                    }
                }
                item(key = "sessions") {
                    SettingsGroup(title = "Open SSH sessions") {
                        LabeledChoice("Close when not used for") {
                            SegmentedChoice(
                                IDLE_MINUTES, configState.sshIdleTimeoutMin,
                                { minutes ->
                                    configViewModel.setSshIdleTimeoutMin(minutes)
                                    securityPrefs.sshIdleTimeoutMinutes = minutes
                                    sshSession.setIdleTimeoutMinutes(minutes)
                                },
                                { if (it == 0) "Never" else "$it min" }, Modifier.fillMaxWidth()
                            )
                        }
                        NavRow(
                            title = "Close all now",
                            hint = "Changing the connection above does this too",
                            icon = Icons.Default.LinkOff,
                            showChevron = false,
                            onClick = {
                                scope.launch {
                                    val closed = withContext(Dispatchers.IO) { sshSession.disconnectConnectedSessions("settings_manual_disconnect") }
                                    messenger.notify(
                                        context,
                                        if (closed > 0) "Closed $closed session${if (closed == 1) "" else "s"}" else "No session is open",
                                        FeedbackLevel.INFO
                                    )
                                }
                            }
                        )
                        NavRow(
                            title = "Copy the keep-alive command",
                            hint = "Run it on a node that drops idle sessions",
                            icon = Icons.Default.ContentCopy,
                            showChevron = false,
                            onClick = { onCopyText(SshConnectionManager.SERVER_SIDE_KEEPALIVE_COMMAND, "sshd keepalive command") }
                        )
                    }
                }
                item(key = "node_defaults") {
                    val defaults = remember { com.opsdeck.app.config.AppCatalog.current.nodes }
                    Text(
                        text = "New nodes start with user ${defaults.defaultSshUser} and port ${defaults.defaultSshPort}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textMuted,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            SettingsPage.SSH -> item(key = "ssh") {
                SshSignInPage(
                    securityPrefs = securityPrefs,
                    onCfTokenChange = { configViewModel.setCfTokenInput(it) },
                    onCfZoneIdChange = { configViewModel.setCfZoneIdInput(it) },
                    errorBoundary = errorBoundary,
                    onCredentialsSaved = onCredentialsSaved,
                    onUnsavedChange = { hasUnsaved = it },
                    restoreVersion = backupRestoreVersion
                )
            }

            SettingsPage.CLOUDFLARE -> item(key = "cloudflare") {
                CloudflarePage(
                    securityPrefs = securityPrefs,
                    token = configState.cfTokenInput,
                    onTokenChange = { configViewModel.setCfTokenInput(it) },
                    zoneId = configState.cfZoneIdInput,
                    onZoneIdChange = { configViewModel.setCfZoneIdInput(it) },
                    onSaved = onCredentialsSaved,
                    onUnsavedChange = { hasUnsaved = it }
                )
            }

            SettingsPage.CLOUD -> item(key = "cloud") { ConfigCloudReIpCard(backupRestoreVersion, onUnsavedChange = { hasUnsaved = it }) }

            SettingsPage.TAILSCALE -> item(key = "tailscale") { ConfigTailscaleCard(backupRestoreVersion, onUnsavedChange = { hasUnsaved = it }) }

            SettingsPage.BACKUP -> {
                item(key = "export_import") { ExportImportPage(onImported = onConfigRestored) }
                if (serverTools.isShown) item(key = "node_list") { NodeListFileGroup(onFleetChanged = onFleetInventoryChanged) }
            }

            SettingsPage.LOG -> item(key = "log") { SafeLogWarningsCard() }
        }
    }
}

@Composable
private fun LabeledChoice(label: String, choice: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
        choice()
    }
}
