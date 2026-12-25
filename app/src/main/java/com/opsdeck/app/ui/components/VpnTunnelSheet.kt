package com.opsdeck.app.ui.components

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.rememberLazyListState
import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.ui.vpn.VpnAdBlockController
import com.opsdeck.app.ui.vpn.VpnHeroPowerCard
import com.opsdeck.app.ui.vpn.VpnRoutingAndBatteryCard
import com.opsdeck.app.ui.vpn.VpnLatencyChip
import com.opsdeck.app.ui.vpn.VpnLatencyHistoryCard
import com.opsdeck.app.ui.vpn.runLatencyTest
import com.opsdeck.app.ui.vpn.VpnPerAppController
import com.opsdeck.app.ui.vpn.VpnPerAppOverlayDialogs
import com.opsdeck.app.ui.vpn.VpnServerSwitchRuleCard
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.ui.vpn.vpnAdBlockSectionFromController
import com.opsdeck.app.ui.vpn.vpnConfigSectionItems
import com.opsdeck.app.ui.vpn.vpnPerAppSectionItems
import com.opsdeck.app.vpn.BlockedSiteRecorder
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class VpnSubTab(@StringRes val labelRes: Int) {
    CONNECT(R.string.vpn_tab_connect),
    CONFIG(R.string.vpn_tab_config),
    ADBLOCK(R.string.vpn_tab_adblock),
    APPS(R.string.vpn_tab_apps)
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
    val resources = LocalResources.current
    val messenger = LocalAppMessenger.current
    val uiState by vpnViewModel.uiState.collectAsStateWithLifecycle()
    val settings = uiState.settings

    // Coarse connection state & switch reason only — 2-3s speed ticks stay isolated inside VpnHeroPowerCard
    val connectionState by vpnViewModel.connectionState.collectAsStateWithLifecycle()
    val runtime by OpsDeckVpnService.state.collectAsStateWithLifecycle()
    val blockedRecording by BlockedSiteRecorder.state.collectAsStateWithLifecycle()
    val lastSwitchReason by vpnViewModel.lastSwitchReason.collectAsStateWithLifecycle()

    var activeSubTabName by rememberSaveable { mutableStateOf(VpnSubTab.CONNECT.name) }
    val activeSubTab = VpnSubTab.entries.find { it.name == activeSubTabName } ?: VpnSubTab.CONNECT

    var importUriInput by remember { mutableStateOf("") }
    var subscriptionUrlInput by remember { mutableStateOf("") }
    var qrProfileToShare by remember { mutableStateOf<VpnProfile?>(null) }
    var showSniTesterDialog by remember { mutableStateOf(false) }
    var showRecoverySheet by remember { mutableStateOf(false) }
    val adBlockController = remember { VpnAdBlockController() }
    val perAppController = remember { VpnPerAppController() }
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
                messenger.notify(context, resources.getString(R.string.vpn_qr_none), FeedbackLevel.WARNING)
                return@launch
            }
            val clean = decoded.trim()
            if (clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true)) {
                subscriptionUrlInput = clean
                vpnViewModel.importSubscriptionUrl(clean) { added, updated, total, err ->
                    if (err != null) messenger.notify(context, err, FeedbackLevel.ERROR)
                    else if (updated > 0) messenger.notify(context, resources.getString(R.string.vpn_sub_updated, added, updated, total), FeedbackLevel.SUCCESS)
                    else messenger.notify(context, resources.getString(R.string.vpn_qr_sub, added, total), FeedbackLevel.SUCCESS)
                }
            } else {
                val parsedBatch = com.opsdeck.app.vpn.VpnSubscriptionImporter.parseSubscriptionPayload(clean)
                if (parsedBatch.isEmpty()) {
                    messenger.notify(context, resources.getString(R.string.vpn_qr_invalid), FeedbackLevel.WARNING)
                } else {
                    val bulk = vpnViewModel.quickImportBulk(clean)
                    if (bulk > 0) {
                        messenger.notify(context, resources.getString(R.string.vpn_qr_imported, bulk), FeedbackLevel.SUCCESS)
                    } else {
                        val firstKey = com.opsdeck.app.vpn.VpnSubscriptionImporter.canonicalProfileKey(parsedBatch.first().vlessUri)
                        val existing = settings.profiles.find { com.opsdeck.app.vpn.VpnSubscriptionImporter.canonicalProfileKey(it.vlessUri) == firstKey }
                        if (existing != null) {
                            vpnViewModel.persistSettings(settings.withChosenServer(existing.id), markDirtyIfConnected = false)
                            messenger.notify(context, resources.getString(R.string.vpn_already_selected, existing.name), FeedbackLevel.INFO)
                        } else {
                            messenger.notify(context, resources.getString(R.string.vpn_qr_all_saved), FeedbackLevel.INFO)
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
            messenger.notify(context, resources.getString(R.string.vpn_camera_unavailable), FeedbackLevel.WARNING)
        }
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            if (pendingStartProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) {
                val cur = vpnViewModel.uiState.value.settings
                vpnViewModel.persistSettings(cur.copy(adBlockOnlyMode = true), markDirtyIfConnected = false)
            }
            vpnViewModel.clearPendingConfigChanges()
            OpsDeckVpnService.startVpn(context, pendingStartProfileId, honorSwitchRule = pendingHonorSwitchRule)
            if (pendingStartProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) {
                messenger.notify(context, resources.getString(R.string.vpn_adonly_enabled), FeedbackLevel.SUCCESS)
            }
            // First connect goes through the consent screen: still ask for notifications (Android 13+) so the VPN
            // notification with its Disconnect action is visible
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            messenger.notify(context, resources.getString(R.string.vpn_permission_denied), FeedbackLevel.WARNING)
        }
        pendingStartProfileId = null
    }

    fun requestConnect(profileId: String?, honorSwitchRule: Boolean = true) {
        val currentSettings = vpnViewModel.uiState.value.settings
        val anySynced = currentSettings.profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) }
        val targetProfile = currentSettings.profiles.find { it.id == profileId } ?: currentSettings.activeProfile
        if (targetProfile == null) {
            messenger.notify(context, resources.getString(R.string.vpn_add_first), FeedbackLevel.WARNING)
            activeSubTabName = VpnSubTab.CONFIG.name
            return
        }
        val allowAutoPickOther = honorSwitchRule && currentSettings.switchRule != VpnServerSwitchRule.MANUAL_STRICT && anySynced
        if (XrayConfigBuilder.parseProxyUri(targetProfile.vlessUri) == null && !allowAutoPickOther) {
            messenger.notify(
                context,
                resources.getString(R.string.vpn_needs_uri, targetProfile.name),
                FeedbackLevel.WARNING
            )
            activeSubTabName = VpnSubTab.CONFIG.name
            return
        }
        val unsupported = VpnServerSwitchEngine.unsupportedReason(targetProfile)
        if (unsupported != null && !allowAutoPickOther) {
            // Said before anything is stopped: a running tunnel stays up
            messenger.notify(context, resources.getString(R.string.vpn_server_unsupported, targetProfile.name, unsupported), FeedbackLevel.ERROR)
            return
        }
        val targetId = targetProfile.id
        if (currentSettings.activeProfileId != targetId || currentSettings.adBlockOnlyMode) {
            vpnViewModel.persistSettings(
                currentSettings.withChosenServer(targetId),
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
            messenger.notify(context, resources.getString(R.string.vpn_adonly_disabled), FeedbackLevel.INFO)
            return
        }
        val prepIntent = VpnService.prepare(context)
        if (prepIntent != null) {
            pendingStartProfileId = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
            pendingHonorSwitchRule = false
            vpnPermissionLauncher.launch(prepIntent)
        } else {
            vpnViewModel.persistSettings(
                // Leave adBlockEnabled alone: it is the VPN's AdBlock switch (VPN Only vs VPN + AdBlock).
                currentSettings.copy(adBlockOnlyMode = true),
                markDirtyIfConnected = false
            )
            vpnViewModel.clearPendingConfigChanges()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            OpsDeckVpnService.startVpn(context, OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, honorSwitchRule = false)
            messenger.notify(context, resources.getString(R.string.vpn_adonly_enabled), FeedbackLevel.SUCCESS)
        }
    }

    /** Restarts the running mode with the saved settings: Block Ad Only stays Block Ad Only. */
    fun applyPendingChanges() {
        val live = OpsDeckVpnService.state.value
        when {
            live.state != VpnConnectionState.CONNECTED && live.state != VpnConnectionState.CONNECTING -> return
            live.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY -> requestBlockAdOnly(true)
            else -> requestConnect(live.activeProfileId, honorSwitchRule = false)
        }
    }

    LaunchedEffect(activeSubTab) {
        if (activeSubTab == VpnSubTab.APPS) {
            vpnViewModel.ensureInstalledAppsLoaded()
        }
    }

    val isConnected = connectionState == VpnConnectionState.CONNECTED
    val isTunnelActive = isConnected || connectionState == VpnConnectionState.CONNECTING
    val isAdBlockOnlyMode = if (isConnected) {
        runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
    } else {
        settings.adBlockOnlyMode
    }
    val effectiveActiveProfile = (if (isConnected) settings.profiles.find { it.id == runtime.activeProfileId } else null)
        ?: settings.activeProfile
    val parsedUrisById = remember(settings.profiles) {
        settings.profiles.associate { it.id to XrayConfigBuilder.parseVlessUri(it.vlessUri) }
    }
    val syncedCount = remember(parsedUrisById) { parsedUrisById.values.count { it != null } }
    val enabledAdBlockSet = remember(settings.enabledAdBlockListIds) { settings.enabledAdBlockListIds.toSet() }

    var confirmLeaveVpn by rememberSaveable { mutableStateOf(false) }
    if (confirmLeaveVpn) {
        ConfirmActionDialog(
            title = stringResource(R.string.vpn_adonly_confirm_title),
            message = stringResource(R.string.vpn_adonly_confirm_body, runtime.activeProfileName.ifBlank { "VPN" }),
            confirmLabel = stringResource(R.string.vpn_adonly_confirm_switch),
            onConfirm = { requestBlockAdOnly(true) },
            onDismiss = { confirmLeaveVpn = false }
        )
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
                    CappedFontScale {
                        Text(
                            text = stringResource(tab.labelRes),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (isConnected && uiState.hasPendingConfigChanges) {
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    applyPendingChanges()
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.vpn_apply_reconnect), fontWeight = FontWeight.SemiBold)
            }
        }

        // Each section keeps its own scroll position
        val listStates = VpnSubTab.entries.associateWith { rememberLazyListState() }
        LazyColumn(
            state = listStates.getValue(activeSubTab),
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
                            else if (settings.adBlockOnlyMode) requestBlockAdOnly(true)
                            else requestConnect(settings.activeProfile?.id, honorSwitchRule = true)
                        },
                        onOpenRecovery = { showRecoverySheet = true },
                        onSelectAdBlockOnly = { adOnly ->
                            vpnViewModel.persistSettings(settings.copy(adBlockOnlyMode = adOnly), markDirtyIfConnected = false)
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
                            Text(stringResource(R.string.vpn_servers_title, settings.profiles.size), style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                            Text(stringResource(R.string.vpn_servers_subtitle, syncedCount, settings.profiles.size), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                        }
                        OutlinedButton(
                            onClick = { runLatencyTest(vpnViewModel, context, messenger) },
                            enabled = !uiState.isProbingDelays && syncedCount > 0,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            if (uiState.isProbingDelays) CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (uiState.isProbingDelays) stringResource(R.string.vpn_testing) else stringResource(R.string.vpn_test_latency), fontSize = 12.sp)
                        }
                    }
                }

                if (settings.profiles.isEmpty()) {
                    item(key = "vpn_quick_empty") {
                        AppCard {
                            Text(
                                text = if (com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES.size > 0) stringResource(R.string.vpn_servers_empty_seed) else stringResource(R.string.vpn_servers_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textSecondary
                            )
                        }
                    }
                } else {
                    items(items = settings.profiles, key = { "vpn_quick_${it.id}" }) { profile ->
                        // Block Ad Only uses no server, so none is highlighted in that mode
                        val isSelected = !isAdBlockOnlyMode && profile.id == settings.activeProfile?.id
                        val isSynced = parsedUrisById[profile.id] != null
                        val isRowSyncing = profile.id in uiState.syncingProfileIds
                        val linkedNode = findLinkedNode(profile)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) MaterialTheme.colorScheme.secondaryContainer else AppColors.surface)
                                .selectable(selected = isSelected, role = Role.RadioButton) {
                                    // With a tunnel up or starting, requestConnect validates the server, saves it and moves to it
                                    if (isTunnelActive) requestConnect(profile.id, honorSwitchRule = false)
                                    else vpnViewModel.persistSettings(
                                        settings.withChosenServer(profile.id),
                                        markDirtyIfConnected = false
                                    )
                                }
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            RadioButton(selected = isSelected, onClick = null)
                            Text(
                                text = profile.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = AppColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.weight(1f)
                            )
                            val cfBadge = profile.cfOverrideBadgeLabel(defaultPort = parsedUrisById[profile.id]?.port ?: 443)
                            if (cfBadge != null) {
                                TagChip(text = "CDN")
                            }
                            VpnLatencyChip(profile)
                            if (!isSynced && linkedNode == null) TagChip(text = stringResource(R.string.vpn_no_link))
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
                                    else Text(stringResource(R.string.vpn_sync), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }

                item(key = "vpn_switch_rule", contentType = "switch_rule") {
                    VpnServerSwitchRuleCard(
                        settings = settings,
                        lastSwitchReason = if (isConnected) lastSwitchReason else "",
                        onSelectRule = { rule ->
                            vpnViewModel.persistSettings(settings.copy(switchRule = rule), markDirtyIfConnected = false)
                        },
                        onSelectCountry = { code ->
                            vpnViewModel.persistSettings(settings.copy(preferredCountryCode = code), markDirtyIfConnected = false)
                        },
                        onToggleSkipHkCn = { on ->
                            vpnViewModel.persistSettings(settings.copy(autoSwitchSkipHkCn = on), markDirtyIfConnected = false)
                        },
                        onSelectInterval = { interval ->
                            vpnViewModel.persistSettings(settings.copy(autoCheckIntervalMinutes = interval.minutes), markDirtyIfConnected = false)
                        },
                        onSelectProbeUrl = { url ->
                            vpnViewModel.persistSettings(settings.copy(probeTestUrl = url), markDirtyIfConnected = false)
                            messenger.notify(context, resources.getString(R.string.vpn_latency_address_set, url.removePrefix("https://").removePrefix("http://")), FeedbackLevel.INFO)
                        }
                    )
                }

                item(key = "vpn_latency_history") {
                    VpnLatencyHistoryCard(profiles = settings.profiles)
                }

                item(key = "vpn_routing_battery") {
                    VpnRoutingAndBatteryCard(
                        settings = settings,
                        lanHttpPort = if (runtime.lanHttpPort > 0) runtime.lanHttpPort else 10809,
                        lanSocksPort = if (runtime.lanSocksPort > 0) runtime.lanSocksPort else 10808,
                        onCopyProxyAddress = { address ->
                            ShareUtils.copyToClipboard(context, address, "LAN Proxy", showLegacyToast = false)
                            messenger.notify(context, resources.getString(R.string.vpn_copied, address), FeedbackLevel.SUCCESS)
                        },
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
                            messenger.notify(context, resources.getString(R.string.vpn_uri_invalid), FeedbackLevel.ERROR)
                        } else if (single.id in existingIdsBefore) {
                            importUriInput = ""
                            messenger.notify(context, resources.getString(R.string.vpn_already_selected, single.name), FeedbackLevel.INFO)
                        } else {
                            importUriInput = ""
                            messenger.notify(context, resources.getString(R.string.vpn_added, single.name), FeedbackLevel.SUCCESS)
                        }
                    } else {
                        importUriInput = ""
                        messenger.notify(context, resources.getString(R.string.vpn_imported, count), FeedbackLevel.SUCCESS)
                    }
                },
                subscriptionUrlInput = subscriptionUrlInput,
                onSubscriptionUrlInputChange = { subscriptionUrlInput = it },
                isImportingSubscription = uiState.isImportingSubscription,
                onImportSubscriptionClick = {
                    vpnViewModel.importSubscriptionUrl(subscriptionUrlInput) { added, updated, total, err ->
                        if (err != null) {
                            messenger.notify(context, err, FeedbackLevel.ERROR)
                        } else if (updated > 0) {
                            subscriptionUrlInput = ""
                            messenger.notify(context, resources.getString(R.string.vpn_sub_updated, added, updated, total), FeedbackLevel.SUCCESS)
                        } else if (added == 0) {
                            messenger.notify(context, resources.getString(R.string.vpn_sub_all_saved, total), FeedbackLevel.INFO)
                        } else {
                            subscriptionUrlInput = ""
                            messenger.notify(context, resources.getString(R.string.vpn_sub_imported, added, total), FeedbackLevel.SUCCESS)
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
                            messenger.notify(context, resources.getString(R.string.vpn_sync_none), FeedbackLevel.WARNING)
                        } else {
                            messenger.notify(
                                context,
                                resources.getString(R.string.vpn_synced, ok, total),
                                if (ok == total) FeedbackLevel.SUCCESS else if (ok > 0) FeedbackLevel.WARNING else FeedbackLevel.ERROR
                            )
                        }
                    }
                },
                onRestoreFleetClick = {
                    val restored = vpnViewModel.restoreDefaultFleetServers()
                    if (restored == 0) {
                        messenger.notify(context, resources.getString(R.string.vpn_restore_none, DEFAULT_FLEET_VPN_PROFILES.size), FeedbackLevel.INFO)
                    } else {
                        messenger.notify(context, resources.getString(R.string.vpn_restored, restored), FeedbackLevel.SUCCESS)
                    }
                },
                findLinkedNode = ::findLinkedNode,
                onSelectProfile = { profile ->
                    if (isTunnelActive) requestConnect(profile.id, honorSwitchRule = false)
                    else vpnViewModel.persistSettings(settings.withChosenServer(profile.id), markDirtyIfConnected = false)
                },
                onSelectRoutingOverride = { profile, mode ->
                    val updatedProfiles = settings.profiles.map {
                        if (it.id == profile.id) it.copy(routingModeOverride = mode) else it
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

            VpnSubTab.ADBLOCK -> vpnAdBlockSectionFromController(
                uiState = uiState,
                runtime = runtime,
                enabledAdBlockSet = enabledAdBlockSet,
                controller = adBlockController,
                vpnViewModel = vpnViewModel,
                context = context,
                messenger = messenger,
                onToggleBlockAdOnly = { enable ->
                    // Leaving a VPN sends traffic direct, so that needs a yes
                    if (enable && isTunnelActive && runtime.activeProfileId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) confirmLeaveVpn = true
                    else requestBlockAdOnly(enable)
                },
                onApplyNow = ::applyPendingChanges,
                recording = blockedRecording,
                onOpenPerAppTab = { activeSubTabName = VpnSubTab.APPS.name }
            )

            VpnSubTab.APPS -> vpnPerAppSectionItems(uiState, perAppController, vpnViewModel, context, messenger)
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
            effectiveActiveProfile?.let { editingProfile = it } ?: run { activeSubTabName = VpnSubTab.CONFIG.name }
        },
        onDismissRecovery = { showRecoverySheet = false },
        onDismissSniTester = { showSniTesterDialog = false }
    )

    VpnPerAppOverlayDialogs(uiState, perAppController, vpnViewModel, context, messenger)
}
