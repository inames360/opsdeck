package com.opsdeck.app.ui.components

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.R
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.ui.vpn.AdBlockStart
import com.opsdeck.app.ui.vpn.VpnAdBlockActions
import com.opsdeck.app.ui.vpn.VpnApplyButton
import com.opsdeck.app.ui.vpn.VpnAdBlockInputs
import com.opsdeck.app.ui.vpn.VpnAddField
import com.opsdeck.app.ui.vpn.VpnAddNotice
import com.opsdeck.app.ui.vpn.VpnAddServerSheet
import com.opsdeck.app.ui.vpn.VpnAppsPageDialogs
import com.opsdeck.app.ui.vpn.VpnAppsPageState
import com.opsdeck.app.ui.vpn.VpnEverydaySettingsCard
import com.opsdeck.app.ui.vpn.VpnExpertCard
import com.opsdeck.app.ui.vpn.VpnHeroPowerCard
import com.opsdeck.app.ui.vpn.VpnHomeCard
import com.opsdeck.app.ui.vpn.VpnLatencyHistoryCard
import com.opsdeck.app.ui.vpn.VpnPage
import com.opsdeck.app.ui.vpn.VpnPageHeader
import com.opsdeck.app.ui.vpn.VpnServerActions
import com.opsdeck.app.ui.vpn.VpnSetupCard
import com.opsdeck.app.ui.vpn.VpnServerPageState
import com.opsdeck.app.ui.vpn.VpnServerTestsCard
import com.opsdeck.app.ui.vpn.VpnTrafficSheet
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.ui.vpn.rememberVpnPageStack
import com.opsdeck.app.ui.vpn.rememberVpnSetup
import com.opsdeck.app.ui.vpn.routeTroubleText
import com.opsdeck.app.ui.vpn.runLatencyTest
import com.opsdeck.app.ui.vpn.titleRes
import com.opsdeck.app.ui.vpn.vpnAdBlockPageItems
import com.opsdeck.app.ui.vpn.vpnAppsPageItems
import com.opsdeck.app.ui.vpn.vpnBrokenSitePageItems
import com.opsdeck.app.ui.vpn.vpnFilterListsPageItems
import com.opsdeck.app.ui.vpn.vpnRouteEditPageItems
import com.opsdeck.app.ui.vpn.vpnRoutesPageItems
import com.opsdeck.app.ui.vpn.vpnServerPageItems
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.appsOf
import com.opsdeck.app.vpn.knownMainServerUse
import com.opsdeck.app.vpn.withPickedServer
import com.opsdeck.app.vpn.withAiThroughServer
import com.opsdeck.app.vpn.withPlace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

@Composable
internal fun VpnControlPanel(
    nodes: List<FleetNode>,
    onOpenProxyDialogForNode: ((FleetNode) -> Unit)? = null,
    onOpenAdBlock: (() -> Unit)? = null,
    rootPage: VpnPage = VpnPage.HOME,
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
    val lastSwitchReason by vpnViewModel.lastSwitchReason.collectAsStateWithLifecycle()

    val pages = rememberVpnPageStack(rootPage)
    // Not saved: after the app was recreated behind the app lock, a restored sheet would cover the lock
    var showTrafficSheet by remember { mutableStateOf(false) }
    var showAddServerSheet by remember { mutableStateOf(false) }
    // Shown in the sheet, because a message of the page would be hidden behind it
    var addServerNotice by remember { mutableStateOf<VpnAddNotice?>(null) }

    var importUriInput by remember { mutableStateOf("") }
    var subscriptionUrlInput by remember { mutableStateOf("") }
    var qrProfileToShare by remember { mutableStateOf<VpnProfile?>(null) }
    var showSniTesterDialog by remember { mutableStateOf(false) }
    var showRecoverySheet by remember { mutableStateOf(false) }
    val adBlockInputs = remember { VpnAdBlockInputs() }
    val appsPage = remember { VpnAppsPageState() }
    val routeAppsPage = remember { VpnAppsPageState() }
    var editedRoute by rememberSaveable { mutableStateOf(TrafficKind.AI) }
    // Survive the VPN-permission round trip even if the activity is recreated meanwhile
    var pendingStartProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingHonorSwitchRule by rememberSaveable { mutableStateOf(true) }

    var editingProfile by remember { mutableStateOf<VpnProfile?>(null) }
    var isAddingNewProfile by remember { mutableStateOf(false) }
    var confirmDeleteProfile by remember { mutableStateOf<VpnProfile?>(null) }

    val nodesByHostname = remember(nodes) { nodes.associateBy { it.hostname.lowercase() } }

    fun openAddServer() {
        addServerNotice = null
        showAddServerSheet = true
    }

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

    /**
     * [picked]: the user chose this server, so an automatic rule must not replace it later.
     * [isRestart]: the server in use starts again. It may be a backup, so the user's own choice stays as it is.
     */
    fun requestConnect(profileId: String?, honorSwitchRule: Boolean = true, picked: Boolean = false, isRestart: Boolean = false) {
        val currentSettings = vpnViewModel.uiState.value.settings
        val anySynced = currentSettings.profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) }
        val targetProfile = currentSettings.profiles.find { it.id == profileId } ?: currentSettings.activeProfile
        if (targetProfile == null) {
            messenger.notify(context, resources.getString(R.string.vpn_add_first), FeedbackLevel.WARNING)
            pages.open(VpnPage.SERVER)
            return
        }
        val allowAutoPickOther = honorSwitchRule && currentSettings.switchRule != VpnServerSwitchRule.MANUAL_STRICT && anySynced
        if (XrayConfigBuilder.parseProxyUri(targetProfile.vlessUri) == null && !allowAutoPickOther) {
            messenger.notify(context, resources.getString(R.string.vpn_needs_uri, targetProfile.name), FeedbackLevel.WARNING)
            pages.open(VpnPage.SERVER)
            return
        }
        val unsupported = VpnServerSwitchEngine.unsupportedReason(targetProfile)
        if (unsupported != null && !allowAutoPickOther) {
            // Said before anything is stopped: a running tunnel stays up
            messenger.notify(context, resources.getString(R.string.vpn_server_unsupported, targetProfile.name, unsupported), FeedbackLevel.ERROR)
            return
        }
        val targetId = targetProfile.id
        val chosen = when {
            isRestart -> currentSettings.copy(adBlockOnlyMode = false)
            picked -> currentSettings.withPickedServer(targetId)
            else -> currentSettings.withChosenServer(targetId)
        }
        if (chosen != currentSettings) vpnViewModel.persistSettings(chosen, markDirtyIfConnected = false)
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
            else -> requestConnect(live.activeProfileId, honorSwitchRule = false, isRestart = true)
        }
    }

    fun changeNow(updated: com.opsdeck.app.vpn.VpnSettings) {
        vpnViewModel.persistSettings(updated)
        applyPendingChanges()
    }

    LaunchedEffect(pages.current) {
        if (pages.current == VpnPage.APPS) {
            appsPage.onTop = settings.selectedAppPackages.toSet()
            vpnViewModel.ensureInstalledAppsLoaded()
        }
        if (pages.current == VpnPage.ROUTES) vpnViewModel.ensureInstalledAppsLoaded()
    }
    // Chosen apps on top once the list is there; not on each tap, so a row never moves away under the finger
    LaunchedEffect(pages.current, editedRoute, uiState.installedApps.isEmpty()) {
        if (pages.current == VpnPage.ROUTE_EDIT) {
            vpnViewModel.ensureInstalledAppsLoaded()
            routeAppsPage.onTop = settings.appsOf(editedRoute, uiState.installedApps.mapTo(HashSet()) { it.packageName }, context.packageName)
        }
    }
    BackHandler(enabled = pages.current != pages.root) { pages.back() }

    val isConnected = connectionState == VpnConnectionState.CONNECTED
    val isTunnelActive = isConnected || connectionState == VpnConnectionState.CONNECTING
    val isAdBlockOnlyMode = if (isConnected) {
        runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
    } else {
        settings.adBlockOnlyMode
    }
    val effectiveActiveProfile = (if (isConnected) settings.profiles.find { it.id == runtime.activeProfileId } else null)
        ?: settings.activeProfile
    val mainUse = settings.knownMainServerUse(effectiveActiveProfile, isConnected).takeUnless { isAdBlockOnlyMode }
    val parsedUrisById = remember(settings.profiles) {
        settings.profiles.associate { it.id to XrayConfigBuilder.parseVlessUri(it.vlessUri) }
    }

    val setup = rememberVpnSetup(connectionState)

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

    val serverActions = VpnServerActions(
        onPick = { profile ->
            val rule = settings.switchRule
            when {
                // Already on this server: only the choice becomes the user's, the connection stays up
                isConnected && runtime.activeProfileId == profile.id ->
                    vpnViewModel.persistSettings(settings.withPickedServer(profile.id), markDirtyIfConnected = false)
                // With a tunnel up or starting, requestConnect validates the server, saves it and moves to it
                isTunnelActive -> requestConnect(profile.id, honorSwitchRule = false, picked = true)
                else -> vpnViewModel.persistSettings(settings.withPickedServer(profile.id), markDirtyIfConnected = false)
            }
            if (vpnViewModel.uiState.value.settings.switchRule != rule) {
                messenger.notify(context, resources.getString(R.string.vpn_you_choose_now, profile.name), FeedbackLevel.INFO)
            }
        },
        onEdit = { editingProfile = it },
        onShare = { qrProfileToShare = it },
        onSync = { profile, node ->
            vpnViewModel.syncSingleProfile(profile, node) { ok, msg ->
                messenger.notify(context, msg, if (ok) FeedbackLevel.SUCCESS else FeedbackLevel.ERROR)
            }
        },
        onSelectRouting = { profile, mode ->
            val updatedProfiles = settings.profiles.map { if (it.id == profile.id) it.copy(routingModeOverride = mode) else it }
            vpnViewModel.persistSettings(settings.copy(profiles = updatedProfiles))
        },
        onRemove = { confirmDeleteProfile = it }
    )

    val adBlockActions = VpnAdBlockActions(settings, adBlockInputs, vpnViewModel, context, messenger, isTunnelActive, ::applyPendingChanges)

    val adBlockStart = when {
        isTunnelActive || !settings.usesAdBlockLists() -> null
        // Without a server only Ads only can block
        settings.adBlockOnlyMode || settings.profiles.isEmpty() -> AdBlockStart(R.string.vpn_start_adblock) { requestBlockAdOnly(true) }
        else -> AdBlockStart(R.string.vpn_connect) { requestConnect(settings.activeProfile?.id, honorSwitchRule = true) }
    }

    val haptics = LocalHapticFeedback.current
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        val page = pages.current
        if (page != pages.root) {
            VpnPageHeader(title = stringResource(if (page == VpnPage.ROUTE_EDIT) editedRoute.titleRes else page.titleRes), onBack = pages::back) {
                if (page == VpnPage.SERVER) {
                    IconButton(onClick = { showAddServerSheet = true }) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.vpn_add_server), tint = AppColors.primary)
                    }
                }
                // Ads only always blocks, so there is nothing to switch
                if (page == VpnPage.ADBLOCK && !isAdBlockOnlyMode) {
                    val label = stringResource(R.string.vpn_page_adblock)
                    Switch(
                        checked = settings.adBlockEnabled,
                        onCheckedChange = { vpnViewModel.persistSettings(settings.copy(adBlockEnabled = it)) },
                        modifier = Modifier.semantics { contentDescription = label }
                    )
                }
            }
        }

        if (isConnected && uiState.hasPendingConfigChanges) {
            VpnApplyButton {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                applyPendingChanges()
            }
        }

        // Each page keeps its own scroll position
        val listStates = VpnPage.entries.associateWith { rememberLazyListState() }
        val routeTrouble = if (isConnected) routeTroubleText(runtime) else null
        LazyColumn(
            state = listStates.getValue(page),
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (page == VpnPage.SERVER || page == VpnPage.APPS || page == VpnPage.ROUTE_EDIT) 1.dp else Spacing.md)
        ) {
            when (page) {
                VpnPage.HOME -> if (setup.isShown(connectionState)) {
                    item(key = "vpn_setup") {
                        VpnSetupCard(
                            settings = settings,
                            onAddServer = ::openAddServer,
                            onChoosePlace = { vpnViewModel.persistSettings(settings.withPlace(it)) },
                            onConnect = { requestConnect(settings.activeProfile?.id, honorSwitchRule = true) },
                            onBlockAdsOnly = { requestBlockAdOnly(true) },
                            onSkip = setup::finish
                        )
                    }
                } else {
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
                            onOpenServers = { pages.open(VpnPage.SERVER) },
                            onSelectAdBlockOnly = { adOnly ->
                                vpnViewModel.persistSettings(settings.copy(adBlockOnlyMode = adOnly), markDirtyIfConnected = false)
                            }
                        )
                    }
                    item(key = "vpn_home") {
                        VpnHomeCard(
                            settings = settings,
                            server = effectiveActiveProfile,
                            isAdsOnly = isAdBlockOnlyMode,
                            isConnected = isConnected,
                            routesDown = runtime.routesDown,
                            standIns = runtime.standIns,
                            activeRuleCount = if (isConnected && runtime.adBlockEnabled) runtime.adBlockDomainCount else 0,
                            onOpenTraffic = { showTrafficSheet = true },
                            onOpen = { target -> if (target == VpnPage.ADBLOCK && onOpenAdBlock != null) onOpenAdBlock() else pages.open(target) },
                            onToggleAdBlock = { vpnViewModel.persistSettings(settings.copy(adBlockEnabled = it)) },
                            onChoosePlace = { changeNow(settings.withPlace(it)) },
                            onKeepPlace = { vpnViewModel.persistSettings(settings.copy(placeKept = it), markDirtyIfConnected = false) },
                            onAiThroughServer = { changeNow(settings.withAiThroughServer(it)) }
                        )
                    }
                }

                VpnPage.SERVER -> vpnServerPageItems(
                    settings = settings,
                    state = VpnServerPageState(
                        parsedUrisById = parsedUrisById,
                        syncingProfileIds = uiState.syncingProfileIds,
                        isTestingSpeed = uiState.isProbingDelays,
                        runningProfileId = if (isConnected) runtime.activeProfileId else null,
                        lastSwitchReason = if (isConnected) lastSwitchReason else "",
                        mainUse = mainUse
                    ),
                    findLinkedNode = ::findLinkedNode,
                    actions = serverActions,
                    onChangeRule = { vpnViewModel.persistSettings(it, markDirtyIfConnected = false) },
                    onTestSpeed = { runLatencyTest(vpnViewModel, context, messenger) },
                    onAddServer = ::openAddServer,
                    onOpenRoutes = { pages.open(VpnPage.ROUTES) }
                )

                VpnPage.ADBLOCK -> vpnAdBlockPageItems(
                    settings = settings,
                    showsMainSwitch = page == pages.root && !isAdBlockOnlyMode,
                    isBlocking = isConnected && runtime.adBlockEnabled,
                    geositeRuleCount = uiState.geositeAdsCount,
                    isAdsOnlyRunning = isTunnelActive && runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY,
                    start = adBlockStart,
                    actions = adBlockActions,
                    onToggleAdsOnly = { enable ->
                        // Leaving a VPN sends traffic direct, so that needs a yes
                        if (enable && isTunnelActive && runtime.activeProfileId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) confirmLeaveVpn = true
                        else requestBlockAdOnly(enable)
                    },
                    onOpen = pages::open
                )

                VpnPage.FILTER_LISTS -> vpnFilterListsPageItems(uiState, adBlockInputs, adBlockActions)

                VpnPage.BROKEN_SITE -> vpnBrokenSitePageItems(
                    uiState, adBlockInputs, isBlocking = isConnected && runtime.adBlockEnabled, start = adBlockStart, actions = adBlockActions
                )

                VpnPage.APPS -> vpnAppsPageItems(uiState, appsPage, isAdBlockOnlyMode, { vpnViewModel.persistSettings(it) }, context, messenger)

                VpnPage.ROUTES -> vpnRoutesPageItems(
                    uiState = uiState,
                    adBlockOn = settings.effectiveAdBlock(effectiveActiveProfile),
                    selfPackage = context.packageName,
                    trouble = routeTrouble,
                    mainUse = mainUse,
                    onChange = { vpnViewModel.persistSettings(it) },
                    onEdit = { kind ->
                        editedRoute = kind
                        routeAppsPage.query = ""
                        pages.open(VpnPage.ROUTE_EDIT)
                    }
                )

                VpnPage.ROUTE_EDIT -> vpnRouteEditPageItems(uiState, editedRoute, routeAppsPage, context.packageName) { vpnViewModel.persistSettings(it) }

                VpnPage.MORE -> {
                    item(key = "vpn_more_everyday") {
                        VpnEverydaySettingsCard(
                            settings = settings,
                            lanHttpPort = if (runtime.lanHttpPort > 0) runtime.lanHttpPort else 10809,
                            lanSocksPort = if (runtime.lanSocksPort > 0) runtime.lanSocksPort else 10808,
                            onCopyProxyAddress = { address ->
                                ShareUtils.copyToClipboard(context, address, "LAN Proxy", showLegacyToast = false)
                                messenger.notify(context, resources.getString(R.string.vpn_copied, address), FeedbackLevel.SUCCESS)
                            },
                            onPersistSettings = { updated, markDirty -> vpnViewModel.persistSettings(updated, markDirtyIfConnected = markDirty) }
                        )
                    }
                    item(key = "vpn_more_tests") {
                        SectionTitle(stringResource(R.string.vpn_tests_title), Modifier.padding(bottom = 4.dp))
                        VpnServerTestsCard(
                            settings = settings,
                            onSelectInterval = { interval ->
                                vpnViewModel.persistSettings(settings.copy(autoCheckIntervalMinutes = interval.minutes), markDirtyIfConnected = false)
                            },
                            onSelectProbeUrl = { url ->
                                vpnViewModel.persistSettings(settings.copy(probeTestUrl = url), markDirtyIfConnected = false)
                                messenger.notify(context, resources.getString(R.string.vpn_latency_address_set, url.removePrefix("https://").removePrefix("http://")), FeedbackLevel.INFO)
                            }
                        )
                    }
                    item(key = "vpn_more_events") {
                        AppCard(contentPadding = PaddingValues(0.dp)) {
                            NavRow(
                                title = stringResource(R.string.vpn_report_row),
                                hint = stringResource(R.string.vpn_report_row_hint),
                                onClick = { showRecoverySheet = true }
                            )
                        }
                    }
                    item(key = "vpn_latency_history") { VpnLatencyHistoryCard(profiles = settings.profiles) }
                    item(key = "vpn_more_expert") {
                        SectionTitle(stringResource(R.string.vpn_expert_title), Modifier.padding(bottom = 4.dp))
                        VpnExpertCard(settings, onPersistSettings = { vpnViewModel.persistSettings(it) }, onOpenSniTester = { showSniTesterDialog = true })
                    }
                }
            }
        }
    }

    if (showTrafficSheet) {
        VpnTrafficSheet(
            settings = settings,
            overridingServer = effectiveActiveProfile?.takeIf { it.routingModeOverride != null },
            needsReconnect = isConnected && uiState.hasPendingConfigChanges,
            onChange = { vpnViewModel.persistSettings(it) },
            onApply = ::applyPendingChanges,
            onDismiss = { showTrafficSheet = false }
        )
    }

    if (showAddServerSheet) {
        VpnAddServerSheet(
            linkInput = importUriInput,
            onLinkInputChange = {
                importUriInput = it
                addServerNotice = null
            },
            notice = addServerNotice,
            onImportLink = {
                val count = vpnViewModel.quickImportBulk(importUriInput)
                if (count <= 0) {
                    val existingIdsBefore = vpnViewModel.uiState.value.settings.profiles.map { it.id }.toSet()
                    val single = vpnViewModel.quickImportVless(importUriInput)
                    if (single == null) {
                        addServerNotice = VpnAddNotice(VpnAddField.LINK, resources.getString(R.string.vpn_uri_invalid), isError = true)
                    } else if (single.id in existingIdsBefore) {
                        importUriInput = ""
                        showAddServerSheet = false
                        messenger.notify(context, resources.getString(R.string.vpn_already_selected, single.name), FeedbackLevel.INFO)
                    } else {
                        importUriInput = ""
                        showAddServerSheet = false
                        messenger.notify(context, resources.getString(R.string.vpn_added, single.name), FeedbackLevel.SUCCESS)
                    }
                } else {
                    importUriInput = ""
                        showAddServerSheet = false
                    messenger.notify(context, resources.getString(R.string.vpn_imported, count), FeedbackLevel.SUCCESS)
                }
            },
            subscriptionInput = subscriptionUrlInput,
            onSubscriptionInputChange = {
                subscriptionUrlInput = it
                addServerNotice = null
            },
            onImportSubscription = {
                addServerNotice = null
                /** The import may outlive the sheet. */
                fun tell(text: String, isError: Boolean) {
                    if (showAddServerSheet) addServerNotice = VpnAddNotice(VpnAddField.SUBSCRIPTION, text, isError)
                    else messenger.notify(context, text, if (isError) FeedbackLevel.ERROR else FeedbackLevel.INFO)
                }
                vpnViewModel.importSubscriptionUrl(subscriptionUrlInput) { added, updated, total, err ->
                    if (err != null) {
                        tell(err, isError = true)
                    } else if (updated > 0) {
                        subscriptionUrlInput = ""
                        showAddServerSheet = false
                        messenger.notify(context, resources.getString(R.string.vpn_sub_updated, added, updated, total), FeedbackLevel.SUCCESS)
                    } else if (added == 0) {
                        tell(resources.getString(R.string.vpn_sub_all_saved, total), isError = false)
                    } else {
                        subscriptionUrlInput = ""
                        showAddServerSheet = false
                        messenger.notify(context, resources.getString(R.string.vpn_sub_imported, added, total), FeedbackLevel.SUCCESS)
                    }
                }
            },
            isImportingSubscription = uiState.isImportingSubscription,
            isSyncingNodes = uiState.isSyncingAll,
            builtInServerCount = remember { DEFAULT_FLEET_VPN_PROFILES.size },
            onScanQr = {
                showAddServerSheet = false
                launchQrCameraScan()
            },
            onPickQrImage = {
                showAddServerSheet = false
                qrGalleryLauncher.launch("image/*")
            },
            hasNodes = nodes.isNotEmpty(),
            onSyncNodes = {
                showAddServerSheet = false
                vpnViewModel.syncServersFromNodes(nodes) { ok, total, added ->
                    if (added > 0) {
                        messenger.notify(context, resources.getString(R.string.vpn_nodes_added, added, ok), FeedbackLevel.SUCCESS)
                    } else if (total == 0) {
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
            onEnterByHand = {
                showAddServerSheet = false
                isAddingNewProfile = true
            },
            onRestoreBuiltIn = {
                showAddServerSheet = false
                val restored = vpnViewModel.restoreDefaultFleetServers()
                if (restored == 0) {
                    messenger.notify(context, resources.getString(R.string.vpn_restore_none, DEFAULT_FLEET_VPN_PROFILES.size), FeedbackLevel.INFO)
                } else {
                    messenger.notify(context, resources.getString(R.string.vpn_restored, restored), FeedbackLevel.SUCCESS)
                }
            },
            onDismiss = { showAddServerSheet = false }
        )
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
        // Neither the recovery page nor a saved edit chooses another server or ends Ads only
        onReconnect = { profileId ->
            val live = OpsDeckVpnService.state.value.state
            if (live == VpnConnectionState.CONNECTED || live == VpnConnectionState.CONNECTING) applyPendingChanges()
            else requestConnect(profileId, honorSwitchRule = false, isRestart = true)
        },
        onDismissEditor = {
            isAddingNewProfile = false
            editingProfile = null
        },
        onDismissDelete = { confirmDeleteProfile = null },
        onDismissQr = { qrProfileToShare = null },
        onOpenSniTester = { showSniTesterDialog = true },
        onEditActiveProfile = {
            effectiveActiveProfile?.let { editingProfile = it } ?: run { pages.open(VpnPage.SERVER) }
        },
        onDismissRecovery = { showRecoverySheet = false },
        onDismissSniTester = { showSniTesterDialog = false }
    )

    VpnAppsPageDialogs(settings, appsPage, context.packageName, onChange = { updated, markDirty -> vpnViewModel.persistSettings(updated, markDirtyIfConnected = markDirty) })
}
