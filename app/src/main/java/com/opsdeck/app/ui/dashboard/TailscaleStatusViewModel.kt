package com.opsdeck.app.ui.dashboard

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.model.TailscaleLocalDetector
import com.opsdeck.app.model.TailscaleLocalStatus
import com.opsdeck.app.model.TailscalePeerSummary
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class TailscaleCardState(
    val local: TailscaleLocalStatus = TailscaleLocalStatus(),
    val peers: TailscalePeerSummary? = null,
    /** Why peer counts are missing, shown in place of them. */
    val peersNote: String = "",
    /** Tailnet configured for the Tailscale API in Settings (blank when unset). */
    val apiTailnet: String = "",
    val loaded: Boolean = false
)

/** Only a 403 means that the token lacks a right. Without internet, or with an expired token, that hint would mislead. */
internal fun peersNoteFor(error: Throwable): String {
    val message = error.message.orEmpty()
    return when {
        "(HTTP 403)" in message -> "Peers unavailable: the API token needs device read access"
        "(HTTP 401)" in message -> "Peers could not be loaded: Tailscale does not accept the API token"
        else -> "Peers could not be loaded"
    }
}

/**
 * Read-only Tailscale status for the Home card. Refreshes when a VPN network appears, changes or goes away, and
 * every [LOCAL_REFRESH_MS] while the card is on screen; peer counts come from the Tailscale API at most every
 * [PEER_REFRESH_MS] and only when an API token or OAuth client is configured.
 */
class TailscaleStatusViewModel(
    application: Application,
    private val container: AppContainer
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppContainer.get(application.applicationContext))

    val state: StateFlow<TailscaleCardState> = statusFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), TailscaleCardState())

    private fun statusFlow(): Flow<TailscaleCardState> = channelFlow {
        val app = getApplication<Application>()
        val ticks = Channel<Unit>(Channel.CONFLATED)
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                ticks.trySend(Unit)
            }

            override fun onLost(network: Network) {
                ticks.trySend(Unit)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                ticks.trySend(Unit)
            }
        }
        val vpnRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val registered = cm != null && runCatching { cm.registerNetworkCallback(vpnRequest, callback) }
            .onFailure { e -> SafeLog.w(TAG, "registerNetworkCallback", e) }
            .isSuccess
        val ticker = launch {
            while (isActive) {
                ticks.trySend(Unit)
                delay(LOCAL_REFRESH_MS)
            }
        }

        var peers: TailscalePeerSummary? = null
        var peersNote = ""
        var peersFetchedAtMs = 0L
        try {
            ticks.consumeEach {
                val runtimeState = OpsDeckVpnService.state.value.state
                val opsDeckActive = runtimeState == VpnConnectionState.CONNECTED || runtimeState == VpnConnectionState.CONNECTING
                val local = withContext(Dispatchers.IO) { TailscaleLocalDetector.read(app, opsDeckActive) }
                val apiSettings = withContext(Dispatchers.IO) { container.securityPreferences.loadTailscaleApiSettings() }
                val now = System.currentTimeMillis()
                if (!apiSettings.isConfigured) {
                    peers = null
                    peersNote = "Add a Tailscale API token in Settings to see peers"
                } else if (now - peersFetchedAtMs >= PEER_REFRESH_MS) {
                    peersFetchedAtMs = now
                    container.tailscaleAclGateway.fetchPeerSummary(apiSettings)
                        .onSuccess {
                            peers = it
                            peersNote = ""
                        }
                        .onFailure {
                            peers = null
                            peersNote = peersNoteFor(it)
                        }
                }
                send(
                    TailscaleCardState(
                        local = local,
                        peers = peers,
                        peersNote = peersNote,
                        apiTailnet = apiSettings.effectiveTailnet.takeIf { it != "-" }.orEmpty(),
                        loaded = true
                    )
                )
            }
        } finally {
            ticker.cancel()
            if (registered) {
                runCatching { cm?.unregisterNetworkCallback(callback) }
                    .onFailure { e -> SafeLog.w(TAG, "unregisterNetworkCallback", e) }
            }
        }
    }

    private companion object {
        const val TAG = "TailscaleStatusVM"
        const val LOCAL_REFRESH_MS = 15_000L
        const val PEER_REFRESH_MS = 60_000L
    }
}
