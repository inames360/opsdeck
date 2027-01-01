package com.opsdeck.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opsdeck.app.R
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.vpn.AdBlockStart
import com.opsdeck.app.ui.vpn.ConnectionLogPageState
import com.opsdeck.app.ui.vpn.VpnAdBlockActions
import com.opsdeck.app.ui.vpn.VpnAdBlockInputs
import com.opsdeck.app.ui.vpn.VpnAddNotice
import com.opsdeck.app.ui.vpn.VpnAppsPageState
import com.opsdeck.app.ui.vpn.VpnPageStack
import com.opsdeck.app.ui.vpn.VpnUiState
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.vpn.MainServerUse
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.knownMainServerUse

/** A dialog or sheet above the VPN pages. A new one gets an entry here and a branch in [VpnTunnelOverlayDialogs]. */
internal sealed interface VpnDialog {
    data object Traffic : VpnDialog
    data object AddServer : VpnDialog
    data object NewServer : VpnDialog
    data class EditServer(val server: VpnProfile) : VpnDialog
    data class RemoveServer(val server: VpnProfile) : VpnDialog
    data class ShareServer(val server: VpnProfile) : VpnDialog
    data object Recovery : VpnDialog
    data object SniTester : VpnDialog

    /** Asks before Ads only replaces a running VPN. */
    data object LeaveVpn : VpnDialog
}

/** Knows which [VpnDialog] is open. There is one at most. */
@Stable
internal class OpenVpnDialog(initial: VpnDialog? = null) {
    var current by mutableStateOf(initial)
        private set

    fun open(dialog: VpnDialog) {
        current = dialog
    }

    /** Does nothing when another one is open by now: an import can end long after its sheet was closed. */
    fun close(dialog: VpnDialog) {
        if (current == dialog) current = null
    }

    companion object {
        /** Only the short question comes back: after the app was recreated behind the app lock, a restored sheet would cover the lock. */
        val saver: Saver<OpenVpnDialog, Boolean> = Saver(
            save = { it.current == VpnDialog.LeaveVpn },
            restore = { isAsking -> OpenVpnDialog(if (isAsking) VpnDialog.LeaveVpn else null) }
        )
    }
}

/** What the sheet that adds a server holds. The text stays while the page is open, also after the sheet was closed. */
@Stable
internal class VpnAddServerInputs {
    var link by mutableStateOf("")
    var subscription by mutableStateOf("")

    /** Shown in the sheet, because a message of the page would be hidden behind it. */
    var notice by mutableStateOf<VpnAddNotice?>(null)
}

/** The start that waits for Android's question about the VPN. The first two are saved, because the activity can be recreated behind that question. */
@Stable
internal class PendingVpnStart(savedProfileId: MutableState<String?>, savedHonorSwitchRule: MutableState<Boolean>) {
    var profileId by savedProfileId
    var honorSwitchRule by savedHonorSwitchRule

    /** The tunnel when the user asked for Ads only, until its result was told. */
    var adsOnlyAskedAt by mutableStateOf<VpnRuntimeSnapshot?>(null)
}

/** What the VPN pages remember while they are open. */
@Stable
internal class VpnPanelState(val dialog: OpenVpnDialog, val pendingStart: PendingVpnStart, savedRoute: MutableState<TrafficKind?>) {
    val addServer = VpnAddServerInputs()
    val adBlock = VpnAdBlockInputs()
    val appsPage = VpnAppsPageState()
    val routeAppsPage = VpnAppsPageState()
    val connectionLog = ConnectionLogPageState()

    /** Null is everything without a kind of its own. */
    var editedRoute by savedRoute
}

@Composable
internal fun rememberVpnPanelState(): VpnPanelState {
    val dialog = rememberSaveable(saver = OpenVpnDialog.saver) { OpenVpnDialog() }
    val editedRoute = rememberSaveable { mutableStateOf<TrafficKind?>(TrafficKind.AI) }
    val pendingProfileId = rememberSaveable { mutableStateOf<String?>(null) }
    val pendingHonorSwitchRule = rememberSaveable { mutableStateOf(true) }
    return remember { VpnPanelState(dialog, PendingVpnStart(pendingProfileId, pendingHonorSwitchRule), editedRoute) }
}

/** The settings and the tunnel, and what follows from the two together. [runtime] comes without the speed. */
internal class VpnPanelStatus(
    val uiState: VpnUiState,
    val connection: VpnConnectionState,
    val runtime: VpnRuntimeSnapshot,
    val lastSwitchReason: String
) {
    val settings: VpnSettings = uiState.settings
    val isConnected: Boolean = connection == VpnConnectionState.CONNECTED
    val isTunnelActive: Boolean = isConnected || connection == VpnConnectionState.CONNECTING
    val isAdsOnlyRunning: Boolean = isTunnelActive && runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY

    /** The mode in use, or the one that would start. */
    val isAdsOnly: Boolean = if (isConnected) isAdsOnlyRunning else settings.adBlockOnlyMode

    /** The server in use, or the one that would connect. */
    val server: VpnProfile? = (if (isConnected) settings.profiles.find { it.id == runtime.activeProfileId } else null) ?: settings.activeProfile

    /** Like [server], but also right while the tunnel still starts. Ads only has none, so there it is the chosen one. */
    val serverToRepair: VpnProfile?
        get() = (if (isTunnelActive && !isAdsOnlyRunning) settings.profiles.find { it.id == runtime.activeProfileId } else null) ?: settings.activeProfile

    val mainUse: MainServerUse? = settings.knownMainServerUse(server, isConnected).takeUnless { isAdsOnly }
    val isBlocking: Boolean = isConnected && runtime.adBlockEnabled

    /** A server can have its own ad setting, which wins over the switch. */
    val adServer: VpnProfile? = server?.takeIf { !isAdsOnly && settings.effectiveAdBlock(it) != settings.adBlockEnabled }
}

/** What the parts of the VPN pages share. Made again each time [status] changes. */
internal class VpnPanel(
    val nodes: List<FleetNode>,
    val viewModel: VpnViewModel,
    val status: VpnPanelStatus,
    val state: VpnPanelState,
    val pages: VpnPageStack,
    val messages: VpnMessages,
    val tunnel: VpnTunnelActions,
    val addServer: VpnAddServerActions,
    val qrScan: VpnQrScan
) {
    val settings: VpnSettings get() = status.settings
    val adBlock = VpnAdBlockActions(
        settings, state.adBlock, viewModel, messages.context, messages.messenger, status.isTunnelActive, tunnel::applyChanges
    )

    /** Null while the tunnel runs or nothing is to be blocked. */
    val adBlockStart: AdBlockStart? = when {
        status.isTunnelActive || !settings.usesAdBlockLists() -> null
        // Without a server only Ads only can block
        settings.adBlockOnlyMode || settings.profiles.isEmpty() -> AdBlockStart(R.string.vpn_start_adblock) { tunnel.startAdsOnly() }
        else -> AdBlockStart(R.string.vpn_connect) { tunnel.connect(settings.activeProfile?.id) }
    }

    /** [needsReconnect]: false for a setting that the running tunnel does not use. */
    fun save(updated: VpnSettings, needsReconnect: Boolean = true) = viewModel.persistSettings(updated, markDirtyIfConnected = needsReconnect)

    fun open(dialog: VpnDialog) = state.dialog.open(dialog)
}
