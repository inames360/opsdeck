package com.opsdeck.app.ui.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.opsdeck.app.R
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRuntimeSnapshot

/** The phone's own connection, without the VPN on top of it. */
internal fun hasInternet(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION")
    cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }.any {
        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}.getOrDefault(true)

/** The connections of the phone below the VPN. When they change during a test, its failures say nothing about the servers. */
internal fun phoneNetworks(context: Context): Set<Long> = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION")
    cm.allNetworks.filter { cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true }
        .mapTo(HashSet()) { it.networkHandle }
}.getOrDefault(emptySet())

/** What "Get from my nodes" found. */
internal data class NodeSyncResult(
    /** Servers of a node that got the link of that node, out of [linked]. */
    val updated: Int = 0,
    val linked: Int = 0,
    val added: Int = 0,
    /** Found on a node, but saved before from a link. */
    val known: Int = 0,
    /** Nodes that could not be read, or whose link cannot be used. */
    val failed: Int = 0,
    val firstError: String = ""
)

/** Says what was found and why a node is missing. */
internal fun nodeSyncMessage(context: Context, result: NodeSyncResult): Pair<String, FeedbackLevel> {
    val found = when {
        result.added > 0 || result.known > 0 -> context.getString(R.string.vpn_nodes_added, result.added, result.updated + result.known)
        result.linked > 0 -> context.getString(R.string.vpn_synced, result.updated, result.linked)
        result.failed == 0 -> context.getString(R.string.vpn_sync_none)
        else -> null
    }
    val problem = if (result.failed == 0) null else {
        context.getString(R.string.vpn_nodes_failed, result.failed, result.firstError.removePrefix("ERROR:").trim().take(160))
    }
    val hasServer = result.added + result.known + result.updated > 0
    val level = when {
        hasServer && result.failed == 0 -> FeedbackLevel.SUCCESS
        hasServer || result.failed == 0 -> FeedbackLevel.WARNING
        else -> FeedbackLevel.ERROR
    }
    return listOfNotNull(found, problem).joinToString("\n") to level
}

/** Reads the servers of [nodes]. The first SSH connection can take many seconds, so it says at once that it started. */
internal fun getServersFromNodes(vpnViewModel: VpnViewModel, nodes: List<FleetNode>, context: Context, messenger: AppMessenger?) {
    if (vpnViewModel.uiState.value.isSyncingAll) return
    messenger.notify(context, context.getString(R.string.vpn_nodes_looking), FeedbackLevel.INFO)
    vpnViewModel.syncServersFromNodes(nodes) { result ->
        val (text, level) = nodeSyncMessage(context, result)
        messenger.notify(context, text, level)
    }
}

/** For a link that was saved before. While another server runs, that one stays the choice. */
internal fun alreadySavedText(context: Context, vpnViewModel: VpnViewModel, server: VpnProfile): String {
    val isChosen = vpnViewModel.uiState.value.settings.activeProfileId == server.id
    return context.getString(if (isChosen) R.string.vpn_already_selected else R.string.vpn_already_saved, server.name)
}

/** How the start of Ads only that was asked for at [before] ended: true = it runs, false = it failed, null = not known yet. */
internal fun adsOnlyStartOutcome(before: VpnRuntimeSnapshot, now: VpnRuntimeSnapshot): Boolean? = when {
    now.activeProfileId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY -> null
    now.state == VpnConnectionState.CONNECTED && now.sessionId != before.sessionId -> true
    now.state == VpnConnectionState.ERROR && now != before -> false
    else -> null
}

/** Tells how the start of Ads only went, once it is known. [before] is the state when the user asked for it. */
@Composable
internal fun AdsOnlyStartMessage(before: VpnRuntimeSnapshot?, now: VpnRuntimeSnapshot, messenger: AppMessenger?, onTold: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    LaunchedEffect(before, now.state, now.sessionId) {
        if (before == null) return@LaunchedEffect
        when (adsOnlyStartOutcome(before, now)) {
            true -> messenger.notify(context, resources.getString(R.string.vpn_adonly_enabled), FeedbackLevel.SUCCESS)
            false -> messenger.notify(context, now.statusMessage, FeedbackLevel.ERROR)
            null -> {
                // Ended before it was up
                if (now.state == VpnConnectionState.DISCONNECTED && before.state != VpnConnectionState.DISCONNECTED) onTold()
                return@LaunchedEffect
            }
        }
        onTold()
    }
}
