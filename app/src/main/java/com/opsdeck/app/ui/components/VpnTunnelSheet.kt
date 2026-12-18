package com.opsdeck.app.ui.components

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.ui.vpn.VpnHeroPowerCard
import com.opsdeck.app.ui.vpn.VpnRoutingAndBatteryCard
import com.opsdeck.app.ui.vpn.VpnLatencyHistoryCard
import com.opsdeck.app.ui.vpn.VpnPerAppOverlayDialogs
import com.opsdeck.app.ui.vpn.VpnServerSwitchRuleCard
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.ui.vpn.addMissingAiAppsAction
import com.opsdeck.app.ui.vpn.applyBuiltInPerAppPresetAction
import com.opsdeck.app.ui.vpn.applyCustomPerAppPresetAction
import com.opsdeck.app.ui.vpn.vpnAdBlockSectionItems
import com.opsdeck.app.ui.vpn.vpnConfigSectionItems
import com.opsdeck.app.ui.vpn.vpnPerAppSectionItems
import com.opsdeck.app.vpn.CustomPerAppPreset
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.PerAppPresetApplyMode
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class VpnSubTab(val label: String) {
    CONNECT("Connect"),
    CONFIG("VPN Config"),
    ADBLOCK("AdBlock"),
    APPS("Per-App")
}

@Composable
fun VpnTunnelSheet(
    nodes: List<FleetNode>,
    onDismiss: () -> Unit,
    onOpenProxyDialogForNode: ((FleetNode) -> Unit)? = null
) {
    val sheetAppContext = LocalContext.current.applicationContext
    val coreVersion = remember { com.opsdeck.app.model.AppContainer.get(sheetAppContext).vpnEngineGateway.coreVersion() }
    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = "Xray-core VPN",
            subtitle = coreVersion,
            icon = Icons.Default.Shield,
            onClose = onDismiss
        )
        VpnControlPanel(
            nodes = nodes,
            onOpenProxyDialogForNode = onOpenProxyDialogForNode
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VpnControlPanel(
    nodes: List<FleetNode>,
    onOpenProxyDialogForNode: ((FleetNode) -> Unit)? = null,
    vpnViewModel: VpnViewModel = viewModel()
) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val uiState by vpnViewModel.uiState.collectAsStateWithLifecycle()
    val settings = uiState.settings

    // Coarse connection state & switch reason only — 2-3s speed ticks stay isolated inside VpnHeroPowerCard
    val connectionState by vpnViewModel.connectionState.collectAsStateWithLifecycle()
    val runtime by OpsDeckVpnService.state.collectAsStateWithLifecycle()
    val lastSwitchReason by vpnViewModel.lastSwitchReason.collectAsStateWithLifecycle()

    var activeSubTabName by rememberSaveable { mutableStateOf(VpnSubTab.CONNECT.name) }
    val activeSubTab = VpnSubTab.entries.find { it.name == activeSubTabName } ?: VpnSubTab.CONNECT

    var importUriInput by remember { mutableStateOf("") }
    var subscriptionUrlInput by remember { mutableStateOf("") }
    var qrProfileToShare by remember { mutableStateOf<VpnProfile?>(null) }
    var showSniTesterDialog by remember { mutableStateOf(false) }
    var showRecoverySheet by remember { mutableStateOf(false) }
    var customDomainInput by remember { mutableStateOf("") }
    var customListUrlInput by remember { mutableStateOf("") }
    var appSearchQuery by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }
    var showSelectedOnly by remember { mutableStateOf(false) }
    var presetApplyModeName by rememberSaveable { mutableStateOf(PerAppPresetApplyMode.REPLACE.name) }
    val presetApplyMode = PerAppPresetApplyMode.entries.find { it.name == presetApplyModeName } ?: PerAppPresetApplyMode.REPLACE
    var showSavePerAppPresetDialog by remember { mutableStateOf(false) }
    var confirmDeletePerAppPreset by remember { mutableStateOf<CustomPerAppPreset?>(null) }
    var confirmClearSelectedApps by remember { mutableStateOf(false) }
    // Survive the VPN-permission round trip even if the activity is recreated meanwhile
    var pendingStartProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingHonorSwitchRule by rememberSaveable { mutableStateOf(true) }

    var editingProfile by remember { mutableStateOf<VpnProfile?>(null) }
    var isAddingNewProfile by remember { mutableStateOf(false) }
    var confirmDeleteProfile by remember { mutableStateOf<VpnProfile?>(null) }

    val nodesByHostname = remember(nodes) { nodes.associateBy { it.hostname.lowercase() } }

    fun findLinkedNode(profile: VpnProfile): FleetNode? {
        if (profile.nodeHostname.isBlank()) return null
        return nodesByHostname[profile.nodeHostname.lowercase()]
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    val qrScope = rememberCoroutineScope()

    fun qrTempPhotoFile(): java.io.File {
        val dir = java.io.File(context.cacheDir, "shared").apply { mkdirs() }
        return java.io.File(dir, "qr_scan_tmp.jpg")
    }

    fun handleDecodedQrUri(imageUri: android.net.Uri, deleteTempFile: Boolean = false) {
        qrScope.launch {
            val decoded = withContext(Dispatchers.Default) {
                com.opsdeck.app.model.QrCodeDecoder.decodeFromUri(context, imageUri)
            }
            if (deleteTempFile) {
                runCatching { qrTempPhotoFile().delete() }
            }
            if (decoded.isNullOrBlank()) {
                messenger.notify(context, "No QR code detected in image — try closer framing", FeedbackLevel.WARNING)
                return@launch
            }
            val clean = decoded.trim()
            if (clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true)) {
                subscriptionUrlInput = clean
                vpnViewModel.importSubscriptionUrl(clean) { added, total, err ->
                    if (err != null) messenger.notify(context, err, FeedbackLevel.ERROR)
                    else messenger.notify(context, "QR subscription imported ($added new / $total total)", FeedbackLevel.SUCCESS)
                }
            } else {
                val parsedBatch = com.opsdeck.app.vpn.VpnSubscriptionImporter.parseSubscriptionPayload(clean)
                if (parsedBatch.isEmpty()) {
                    messenger.notify(context, "QR is not a valid vless/vmess/trojan/ss link", FeedbackLevel.WARNING)
                } else {
                    val bulk = vpnViewModel.quickImportBulk(clean)
                    if (bulk > 0) {
                        messenger.notify(context, "Scanned & imported $bulk VPN server(s)", FeedbackLevel.SUCCESS)
                    } else {
                        val firstKey = com.opsdeck.app.vpn.VpnSubscriptionImporter.canonicalProfileKey(parsedBatch.first().vlessUri)
                        val existing = settings.profiles.find { com.opsdeck.app.vpn.VpnSubscriptionImporter.canonicalProfileKey(it.vlessUri) == firstKey }
                        if (existing != null) {
                            vpnViewModel.persistSettings(settings.copy(activeProfileId = existing.id), markDirtyIfConnected = false)
                            messenger.notify(context, "Already saved — selected ${existing.name}", FeedbackLevel.INFO)
                        } else {
                            messenger.notify(context, "All scanned server(s) are already in your list", FeedbackLevel.INFO)
                        }
                    }
                }
            }
        }
    }

    val qrCameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { ok ->
        val photoFile = qrTempPhotoFile()
        if (ok && photoFile.exists() && photoFile.length() > 0L) {
            val uri = runCatching {
                androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    photoFile
                )
            }.getOrNull()
            if (uri != null) {
                handleDecodedQrUri(uri, deleteTempFile = true)
            } else {
                runCatching { photoFile.delete() }
            }
        } else {
            runCatching { photoFile.delete() }
        }
    }

    val qrGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            handleDecodedQrUri(uri, deleteTempFile = false)
        }
    }

    fun launchQrCameraScan() {
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                qrTempPhotoFile()
            )
            qrCameraLauncher.launch(uri)
        }.onFailure { err ->
            com.opsdeck.app.model.SafeLog.w("VpnQrScan", "launchCamera", err)
            messenger.notify(context, "Camera unavailable — try QR Image from gallery", FeedbackLevel.WARNING)
        }
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            vpnViewModel.clearPendingConfigChanges()
            OpsDeckVpnService.startVpn(context, pendingStartProfileId, honorSwitchRule = pendingHonorSwitchRule)
            // First connect goes through the consent screen: still ask for notifications (Android 13+) so the VPN
            // notification with its Disconnect action is visible
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            messenger.notify(context, "VPN permission denied by Android", FeedbackLevel.WARNING)
        }
        pendingStartProfileId = null
    }

    fun requestConnect(profileId: String?, honorSwitchRule: Boolean = true) {
        val currentSettings = vpnViewModel.uiState.value.settings
        val anySynced = currentSettings.profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) }
        val targetProfile = currentSettings.profiles.find { it.id == profileId } ?: currentSettings.activeProfile
        if (targetProfile == null) {
            messenger.notify(context, "Add a VPN server in VPN Config first", FeedbackLevel.WARNING)
            activeSubTabName = VpnSubTab.CONFIG.name
            return
        }
        val allowAutoPickOther = honorSwitchRule && currentSettings.switchRule != VpnServerSwitchRule.MANUAL_STRICT && anySynced
        if (XrayConfigBuilder.parseProxyUri(targetProfile.vlessUri) == null && !allowAutoPickOther) {
            messenger.notify(
                context,
                "${targetProfile.name} needs a live proxy URI — tap Sync SSH or Edit in VPN Config",
                FeedbackLevel.WARNING
            )
            activeSubTabName = VpnSubTab.CONFIG.name
            return
        }
        val targetId = targetProfile.id
        if (currentSettings.activeProfileId != targetId || currentSettings.adBlockOnlyMode) {
            vpnViewModel.persistSettings(
                currentSettings.copy(activeProfileId = targetId, adBlockOnlyMode = false),
                markDirtyIfConnected = false
            )
        }
        vpnViewModel.clearPendingConfigChanges()
        val prepIntent = if (currentSettings.tunnelMode == VpnTunnelMode.PROXY_ONLY) null else VpnService.prepare(context)
        if (prepIntent != null) {
            pendingStartProfileId = targetId
            pendingHonorSwitchRule = honorSwitchRule
            vpnPermissionLauncher.launch(prepIntent)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            OpsDeckVpnService.startVpn(context, targetId, honorSwitchRule = honorSwitchRule)
        }
    }

    fun requestBlockAdOnly(enable: Boolean) {
        val currentSettings = vpnViewModel.uiState.value.settings
        if (!enable) {
            vpnViewModel.persistSettings(currentSettings.copy(adBlockOnlyMode = false), markDirtyIfConnected = false)
            if (runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) {
                OpsDeckVpnService.stopVpn(context)
            }
            messenger.notify(context, "Block Ad Only turned off", FeedbackLevel.INFO)
            return
        }
        vpnViewModel.persistSettings(
            // Leave adBlockEnabled alone: it is the VPN's AdBlock switch (VPN Only vs VPN + AdBlock).
            currentSettings.copy(adBlockOnlyMode = true),
            markDirtyIfConnected = false
        )
        vpnViewModel.clearPendingConfigChanges()
        val prepIntent = VpnService.prepare(context)
        if (prepIntent != null) {
            pendingStartProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
            pendingHonorSwitchRule = false
            vpnPermissionLauncher.launch(prepIntent)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            OpsDeckVpnService.startVpn(context, OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, honorSwitchRule = false)
            messenger.notify(context, "Block Ad Only enabled (direct internet)", FeedbackLevel.SUCCESS)
        }
    }

    LaunchedEffect(activeSubTab) {
        if (activeSubTab == VpnSubTab.APPS) {
            vpnViewModel.ensureInstalledAppsLoaded()
        }
    }

    val isConnected = connectionState == VpnConnectionState.CONNECTED
    val parsedUrisById = remember(settings.profiles) {
        settings.profiles.associate { it.id to XrayConfigBuilder.parseVlessUri(it.vlessUri) }
    }
    val syncedCount = remember(parsedUrisById) { parsedUrisById.values.count { it != null } }
    val selectedPackagesSet = remember(settings.selectedAppPackages) { settings.selectedAppPackages.toSet() }
    val installedPackagesSet = remember(uiState.installedApps) { uiState.installedApps.map { it.packageName }.toSet() }
    val enabledAdBlockSet = remember(settings.enabledAdBlockListIds) { settings.enabledAdBlockListIds.toSet() }

    val filteredApps = remember(uiState.installedApps, appSearchQuery, showSystemApps, showSelectedOnly, selectedPackagesSet) {
        val q = appSearchQuery.trim()
        uiState.installedApps
            .filter { app ->
                (!showSelectedOnly || app.packageName in selectedPackagesSet) &&
                    (showSystemApps || !app.isSystem || app.packageName in selectedPackagesSet) &&
                    (q.isEmpty() || app.label.contains(q, ignoreCase = true) || app.packageName.contains(q, ignoreCase = true))
            }
            .sortedByDescending { it.packageName in selectedPackagesSet }
    }

    val persistPerAppSettings: (VpnSettings, Boolean) -> Unit = { updated, markDirty ->
        vpnViewModel.persistSettings(updated, markDirtyIfConnected = markDirty)
    }

    val haptics = LocalHapticFeedback.current
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            VpnSubTab.entries.forEachIndexed { idx, tab ->
                SegmentedButton(
                    selected = activeSubTab == tab,
                    onClick = { activeSubTabName = tab.name },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = VpnSubTab.entries.size),
                    icon = {}
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (isConnected && uiState.hasPendingConfigChanges) {
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    // Re-apply in the mode that is running: Block Ad Only stays Block Ad Only
                    if (runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) {
                        requestBlockAdOnly(true)
                    } else {
                        requestConnect(settings.activeProfile?.id, honorSwitchRule = false)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Settings changed — Apply & Reconnect", fontWeight = FontWeight.SemiBold)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {

        when (activeSubTab) {
            VpnSubTab.CONNECT -> {
                item(key = "vpn_hero", contentType = "hero") {
                    VpnHeroPowerCard(
                        settings = settings,
                        onToggleConnect = { currentlyActive ->
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (currentlyActive) OpsDeckVpnService.stopVpn(context)
                            else requestConnect(settings.activeProfile?.id, honorSwitchRule = true)
                        },
                        onOpenRecovery = { showRecoverySheet = true }
                    )
                }

                item(key = "vpn_switch_rule", contentType = "switch_rule") {
                    VpnServerSwitchRuleCard(
                        settings = settings,
                        syncedCount = syncedCount,
                        isProbingDelays = uiState.isProbingDelays,
                        lastSwitchReason = if (isConnected) lastSwitchReason else "",
                        onSelectRule = { rule ->
                            vpnViewModel.persistSettings(settings.copy(switchRule = rule), markDirtyIfConnected = false)
                        },
                        onSelectCountry = { code ->
                            vpnViewModel.persistSettings(settings.copy(preferredCountryCode = code), markDirtyIfConnected = false)
                        },
                        onSelectInterval = { interval ->
                            vpnViewModel.persistSettings(settings.copy(autoCheckIntervalMinutes = interval.minutes), markDirtyIfConnected = false)
                        },
                        onSelectProbeUrl = { url ->
                            vpnViewModel.persistSettings(settings.copy(probeTestUrl = url), markDirtyIfConnected = false)
                            messenger.notify(context, "Real-MS endpoint set to ${url.removePrefix("https://").removePrefix("http://")}", FeedbackLevel.INFO)
                        },
                        onTestAllRealMs = {
                            vpnViewModel.probeAllServersRealDelay(applyRuleIfConnected = true) { reachable, total, decision ->
                                val msg = when {
                                    total == 0 -> "Sync at least one VPN server first"
                                    decision != null && decision.shouldSwitch && decision.targetProfile != null ->
                                        "Real MS ($reachable/$total OK) · ${decision.reason}"
                                    reachable == 0 && VpnServerSwitchEngine.lastProbeError.isNotBlank() ->
                                        "Real MS failed (0/$total): ${VpnServerSwitchEngine.lastProbeError.take(90)}"
                                    else -> "Real MS tested ($reachable/$total reachable)"
                                }
                                messenger.notify(
                                    context,
                                    msg,
                                    if (reachable > 0) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING
                                )
                            }
                        }
                    )
                }

                item(key = "vpn_quick_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("VPN Servers (${settings.profiles.size})", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                            Text("$syncedCount/${settings.profiles.size} synced · Tap to switch", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                        }
                        OutlinedButton(
                            onClick = { activeSubTabName = VpnSubTab.CONFIG.name },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("VPN Config", fontSize = 11.sp)
                        }
                    }
                }

                if (settings.profiles.isEmpty()) {
                    item(key = "vpn_quick_empty") {
                        AppCard {
                            Text(
                                text = if (com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES.size > 0) "No VPN servers configured. Open VPN Config to restore the built-in VPN servers or add one." else "No VPN servers configured. Open VPN Config to add one.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textSecondary
                            )
                        }
                    }
                } else {
                    items(items = settings.profiles, key = { "vpn_quick_${it.id}" }) { profile ->
                        val isSelected = profile.id == settings.activeProfile?.id
                        val isSynced = parsedUrisById[profile.id] != null
                        val isRowSyncing = profile.id in uiState.syncingProfileIds
                        val linkedNode = findLinkedNode(profile)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    // While connected, requestConnect validates the server and only then saves the selection
                                    if (isConnected) requestConnect(profile.id, honorSwitchRule = false)
                                    else vpnViewModel.persistSettings(settings.copy(activeProfileId = profile.id), markDirtyIfConnected = false)
                                },
                                leadingIcon = if (isSynced) {
                                    { Icon(Icons.Default.CheckCircle, contentDescription = "Synced", tint = AppColors.success, modifier = Modifier.size(14.dp)) }
                                } else null,
                                label = {
                                    Text(
                                        text = profile.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            )
                            val cfBadge = profile.cfOverrideBadgeLabel(defaultPort = parsedUrisById[profile.id]?.port ?: 443)
                            if (cfBadge != null) {
                                StatusChip(text = cfBadge, level = StatusLevel.OK)
                            }
                            if (profile.lastRealDelayMs > 0L) {
                                StatusChip(
                                    text = "${profile.lastRealDelayMs}ms",
                                    level = when {
                                        profile.lastRealDelayMs < 180L -> StatusLevel.OK
                                        profile.lastRealDelayMs < 350L -> StatusLevel.WARNING
                                        else -> StatusLevel.CRITICAL
                                    }
                                )
                            } else if (profile.lastRealDelayMs == VpnServerSwitchEngine.DELAY_UNREACHABLE) {
                                StatusChip(text = "Down", level = StatusLevel.CRITICAL)
                            }
                            if (!isSynced && linkedNode != null) {
                                OutlinedButton(
                                    onClick = {
                                        vpnViewModel.syncSingleProfile(profile, linkedNode) { ok, msg ->
                                            messenger.notify(context, msg, if (ok) FeedbackLevel.SUCCESS else FeedbackLevel.ERROR)
                                        }
                                    },
                                    enabled = !isRowSyncing,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    if (isRowSyncing) CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                                    else Text("Sync", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                item(key = "vpn_latency_history") {
                    VpnLatencyHistoryCard(profiles = settings.profiles)
                }

                item(key = "vpn_routing_battery") {
                    VpnRoutingAndBatteryCard(
                        settings = settings,
                        onPersistSettings = { updated, markDirty ->
                            vpnViewModel.persistSettings(updated, markDirtyIfConnected = markDirty)
                        }
                    )
                }
            }

            VpnSubTab.CONFIG -> vpnConfigSectionItems(
                settings = settings,
                syncedCount = syncedCount,
                parsedUrisById = parsedUrisById,
                syncingProfileIds = uiState.syncingProfileIds,
                isSyncingAll = uiState.isSyncingAll,
                importUriInput = importUriInput,
                onImportUriInputChange = { importUriInput = it },
                onQuickImportUri = {
                    val count = vpnViewModel.quickImportBulk(importUriInput)
                    if (count <= 0) {
                        val existingIdsBefore = vpnViewModel.uiState.value.settings.profiles.map { it.id }.toSet()
                        val single = vpnViewModel.quickImportVless(importUriInput)
                        if (single == null) {
                            messenger.notify(context, "Invalid proxy URI (supported: vless://, vmess://, trojan://, ss://)", FeedbackLevel.ERROR)
                        } else if (single.id in existingIdsBefore) {
                            importUriInput = ""
                            messenger.notify(context, "Already saved, selected ${single.name}", FeedbackLevel.INFO)
                        } else {
                            importUriInput = ""
                            messenger.notify(context, "Added ${single.name}", FeedbackLevel.SUCCESS)
                        }
                    } else {
                        importUriInput = ""
                        messenger.notify(context, "Imported $count VPN server(s)", FeedbackLevel.SUCCESS)
                    }
                },
                subscriptionUrlInput = subscriptionUrlInput,
                onSubscriptionUrlInputChange = { subscriptionUrlInput = it },
                isImportingSubscription = uiState.isImportingSubscription,
                onImportSubscriptionClick = {
                    vpnViewModel.importSubscriptionUrl(subscriptionUrlInput) { added, total, err ->
                        if (err != null) {
                            messenger.notify(context, err, FeedbackLevel.ERROR)
                        } else if (added == 0) {
                            messenger.notify(context, "All $total server(s) from subscription are already saved", FeedbackLevel.INFO)
                        } else {
                            subscriptionUrlInput = ""
                            messenger.notify(context, "Imported $added new server(s) ($total in subscription)", FeedbackLevel.SUCCESS)
                        }
                    }
                },
                onShowProfileQr = { qrProfileToShare = it },
                onScanQrCameraClick = { launchQrCameraScan() },
                onScanQrGalleryClick = { qrGalleryLauncher.launch("image/*") },
                onOpenSniTesterClick = { showSniTesterDialog = true },
                onAddServerClick = { isAddingNewProfile = true },
                onSyncAllClick = {
                    vpnViewModel.syncAllLinkedProfiles(nodes) { ok, total ->
                        if (total == 0) {
                            messenger.notify(context, "No fleet-linked VPN servers to sync", FeedbackLevel.WARNING)
                        } else {
                            messenger.notify(
                                context,
                                "Synced $ok/$total fleet VPN servers via SSH",
                                if (ok == total) FeedbackLevel.SUCCESS else if (ok > 0) FeedbackLevel.WARNING else FeedbackLevel.ERROR
                            )
                        }
                    }
                },
                onRestoreFleetClick = {
                    val restored = vpnViewModel.restoreDefaultFleetServers()
                    if (restored == 0) {
                        messenger.notify(context, "All ${DEFAULT_FLEET_VPN_PROFILES.size} fleet VPN servers are already linked", FeedbackLevel.INFO)
                    } else {
                        messenger.notify(context, "Restored $restored fleet VPN server(s)", FeedbackLevel.SUCCESS)
                    }
                },
                findLinkedNode = ::findLinkedNode,
                onSelectProfile = { profile ->
                    if (isConnected) requestConnect(profile.id, honorSwitchRule = false)
                    else vpnViewModel.persistSettings(settings.copy(activeProfileId = profile.id), markDirtyIfConnected = false)
                },
                onCycleRoutingOverride = { profile ->
                    val nextOverride = when (profile.routingModeOverride) {
                        null -> VpnRoutingMode.GLOBAL_NO_ROUTING
                        VpnRoutingMode.GLOBAL_NO_ROUTING -> VpnRoutingMode.BYPASS_LAN_AND_PRIVATE
                        VpnRoutingMode.BYPASS_LAN_AND_PRIVATE -> VpnRoutingMode.BYPASS_LAN_AND_CN
                        VpnRoutingMode.BYPASS_LAN_AND_CN -> null
                    }
                    val updatedProfiles = settings.profiles.map {
                        if (it.id == profile.id) it.copy(routingModeOverride = nextOverride) else it
                    }
                    vpnViewModel.persistSettings(settings.copy(profiles = updatedProfiles))
                },
                onSyncSingleProfile = { profile, linkedNode ->
                    vpnViewModel.syncSingleProfile(profile, linkedNode) { ok, msg ->
                        messenger.notify(context, msg, if (ok) FeedbackLevel.SUCCESS else FeedbackLevel.ERROR)
                    }
                },
                onEditProfile = { editingProfile = it },
                onRequestDeleteProfile = { confirmDeleteProfile = it }
            )

            VpnSubTab.ADBLOCK -> vpnAdBlockSectionItems(
                settings = settings,
                enabledAdBlockSet = enabledAdBlockSet,
                isAdBlockOnlyRunning = (runtime.state == VpnConnectionState.CONNECTED || runtime.state == VpnConnectionState.CONNECTING) &&
                    runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY,
                onToggleBlockAdOnly = { enable -> requestBlockAdOnly(enable) },
                cachedCountsByListId = uiState.cachedCountsByListId,
                cachedEligibleByListId = uiState.cachedEligibleByListId,
                listErrorsById = uiState.adBlockListErrors,
                isUpdatingLists = uiState.isUpdatingLists,
                customListUrlInput = customListUrlInput,
                onCustomListUrlInputChange = { customListUrlInput = it },
                customDomainInput = customDomainInput,
                onCustomDomainInputChange = { customDomainInput = it },
                onToggleAdBlock = { vpnViewModel.persistSettings(settings.copy(adBlockEnabled = it)) },
                onToggleAdBlockDns = { vpnViewModel.persistSettings(settings.copy(useAdBlockDns = it)) },
                onUpdateListsClick = {
                    vpnViewModel.updateAdBlockLists { okCount, totalLists, totalDomains ->
                        messenger.notify(
                            context,
                            "Updated $okCount/$totalLists lists ($totalDomains domains cached)",
                            if (okCount == totalLists) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING
                        )
                    }
                },
                onToggleBuiltinList = { listId, checked ->
                    val updated = if (checked) (settings.enabledAdBlockListIds + listId).distinct() else settings.enabledAdBlockListIds - listId
                    vpnViewModel.persistSettings(settings.copy(enabledAdBlockListIds = updated))
                },
                onAddCustomListUrl = {
                    val clean = customListUrlInput.trim()
                    if (clean.startsWith("http://") || clean.startsWith("https://")) {
                        vpnViewModel.persistSettings(settings.copy(customAdBlockListUrls = (settings.customAdBlockListUrls + clean).distinct()))
                        customListUrlInput = ""
                    }
                },
                onRemoveCustomListUrl = { url ->
                    vpnViewModel.persistSettings(settings.copy(customAdBlockListUrls = settings.customAdBlockListUrls - url))
                },
                onAddCustomDomain = {
                    val clean = com.opsdeck.app.vpn.AdBlockListManager.normalizeCustomDomain(customDomainInput)
                    if (clean != null) {
                        vpnViewModel.persistSettings(settings.copy(customBlockedDomains = (settings.customBlockedDomains + clean).distinct()))
                        customDomainInput = ""
                    }
                },
                onRemoveCustomDomain = { domain ->
                    vpnViewModel.persistSettings(settings.copy(customBlockedDomains = settings.customBlockedDomains - domain))
                }
            )

            VpnSubTab.APPS -> vpnPerAppSectionItems(
                settings = settings,
                installedApps = uiState.installedApps,
                filteredApps = filteredApps,
                selectedPackagesSet = selectedPackagesSet,
                installedPackagesSet = installedPackagesSet,
                isLoadingApps = uiState.isLoadingApps,
                appSearchQuery = appSearchQuery,
                onAppSearchQueryChange = { appSearchQuery = it },
                showSystemApps = showSystemApps,
                onToggleShowSystemApps = { showSystemApps = !showSystemApps },
                showSelectedOnly = showSelectedOnly,
                onToggleShowSelectedOnly = { showSelectedOnly = !showSelectedOnly },
                presetApplyMode = presetApplyMode,
                onSelectPresetApplyMode = { presetApplyModeName = it.name },
                onApplyPreset = { preset ->
                    applyBuiltInPerAppPresetAction(
                        preset, settings, installedPackagesSet, presetApplyMode, context.packageName,
                        persistPerAppSettings
                    ) { msg, lvl -> messenger.notify(context, msg, lvl) }
                },
                onAddMissingAiApps = { missing ->
                    addMissingAiAppsAction(
                        missing, settings, context.packageName, persistPerAppSettings
                    ) { msg, lvl -> messenger.notify(context, msg, lvl) }
                },
                onApplyCustomPreset = { customPreset ->
                    applyCustomPerAppPresetAction(
                        customPreset, settings, installedPackagesSet, presetApplyMode, context.packageName,
                        persistPerAppSettings
                    ) { msg, lvl -> messenger.notify(context, msg, lvl) }
                },
                onRequestSaveCustomPreset = { showSavePerAppPresetDialog = true },
                onRequestDeleteCustomPreset = { confirmDeletePerAppPreset = it },
                onRequestClearSelectedApps = { confirmClearSelectedApps = true },
                onSelectPerAppMode = { mode -> vpnViewModel.persistSettings(settings.copy(perAppMode = mode)) },
                onToggleAppPackage = { pkg, isChecked ->
                    val updated = if (isChecked) (settings.selectedAppPackages + pkg).distinct() else settings.selectedAppPackages - pkg
                    vpnViewModel.persistSettings(settings.copy(selectedAppPackages = updated))
                },
                selfPackageName = context.packageName
            )
        }
        }
    }

    VpnTunnelOverlayDialogs(
        context = context,
        nodes = nodes,
        settings = settings,
        connectionState = connectionState,
        vpnViewModel = vpnViewModel,
        messenger = messenger,
        isAddingNewProfile = isAddingNewProfile,
        editingProfile = editingProfile,
        confirmDeleteProfile = confirmDeleteProfile,
        qrProfileToShare = qrProfileToShare,
        showRecoverySheet = showRecoverySheet,
        showSniTesterDialog = showSniTesterDialog,
        onOpenProxyDialogForNode = onOpenProxyDialogForNode,
        onRequestConnect = { profileId, honorSwitchRule -> requestConnect(profileId, honorSwitchRule = honorSwitchRule) },
        onDismissEditor = {
            isAddingNewProfile = false
            editingProfile = null
        },
        onDismissDelete = { confirmDeleteProfile = null },
        onDismissQr = { qrProfileToShare = null },
        onOpenSniTester = { showSniTesterDialog = true },
        onEditActiveProfile = {
            settings.activeProfile?.let { editingProfile = it } ?: run { activeSubTabName = VpnSubTab.CONFIG.name }
        },
        onDismissRecovery = { showRecoverySheet = false },
        onDismissSniTester = { showSniTesterDialog = false }
    )

    VpnPerAppOverlayDialogs(
        settings = settings,
        selfPackageName = context.packageName,
        showSavePresetDialog = showSavePerAppPresetDialog,
        confirmDeletePreset = confirmDeletePerAppPreset,
        confirmClearSelected = confirmClearSelectedApps,
        onDismissSavePreset = { showSavePerAppPresetDialog = false },
        onDismissDeletePreset = { confirmDeletePerAppPreset = null },
        onDismissClearSelected = { confirmClearSelectedApps = false },
        onResetSelectedFilter = { showSelectedOnly = false },
        onPersistSettings = persistPerAppSettings,
        onNotify = { msg, lvl -> messenger.notify(context, msg, lvl) }
    )
}
