package com.opsdeck.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.vpn.AdsOnlyStartMessage
import com.opsdeck.app.ui.vpn.VpnAppsPageDialogs
import com.opsdeck.app.ui.vpn.VpnPage
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.ui.vpn.rememberVpnPageStack
import com.opsdeck.app.ui.vpn.rememberVpnStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun VpnTunnelSheet(
    nodes: List<FleetNode>,
    onDismiss: () -> Unit,
    onOpenProxyDialogForNode: ((FleetNode) -> Unit)? = null
) {
    val sheetAppContext = LocalContext.current.applicationContext
    val coreVersion by produceState("") {
        value = withContext(Dispatchers.IO) { AppContainer.get(sheetAppContext).vpnEngineGateway.coreVersion() }
    }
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

/** All pages of the VPN with their dialogs. A tab starts at [rootPage]. */
@Composable
internal fun VpnControlPanel(
    nodes: List<FleetNode>,
    onOpenProxyDialogForNode: ((FleetNode) -> Unit)? = null,
    onOpenAdBlock: (() -> Unit)? = null,
    rootPage: VpnPage = VpnPage.HOME,
    vpnViewModel: VpnViewModel = viewModel()
) {
    val uiState by vpnViewModel.uiState.collectAsStateWithLifecycle()
    // Without the speed: only VpnHeroPowerCard reads that, or this whole page would be drawn again every few seconds
    val connectionState by vpnViewModel.connectionState.collectAsStateWithLifecycle()
    val runtime by rememberVpnStatus()
    val lastSwitchReason by vpnViewModel.lastSwitchReason.collectAsStateWithLifecycle()

    val state = rememberVpnPanelState()
    val pages = rememberVpnPageStack(rootPage)
    val messages = VpnMessages(LocalContext.current, LocalResources.current, LocalAppMessenger.current)
    val addServer = VpnAddServerActions(vpnViewModel, state.addServer, state.dialog, messages, rememberCoroutineScope())
    val panel = VpnPanel(
        nodes = nodes,
        viewModel = vpnViewModel,
        status = VpnPanelStatus(uiState, connectionState, runtime, lastSwitchReason),
        state = state,
        pages = pages,
        messages = messages,
        tunnel = rememberVpnTunnelActions(vpnViewModel, pages, state.pendingStart, messages),
        addServer = addServer,
        qrScan = rememberVpnQrScan(addServer, messages)
    )

    AdsOnlyStartMessage(state.pendingStart.adsOnlyAskedAt, runtime, messages.messenger, onTold = { state.pendingStart.adsOnlyAskedAt = null })
    BackHandler(enabled = pages.current != pages.root) { pages.back() }
    VpnPanelPages(panel, onOpenAdBlock)
    VpnTunnelOverlayDialogs(panel, onOpenProxyDialogForNode)
    VpnAppsPageDialogs(panel.settings, state.appsPage, messages.context.packageName, onChange = { updated, needsReconnect -> panel.save(updated, needsReconnect) })
}
