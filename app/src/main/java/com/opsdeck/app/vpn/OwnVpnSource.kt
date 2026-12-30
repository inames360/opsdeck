package com.opsdeck.app.vpn

import android.content.Context
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.OwnVpn

/** Tells the rest of the app about the tunnel, see [OwnVpn]. */
internal object OwnVpnSource : OwnVpn.Source {
    private const val MAX_EVENTS = 100

    override val isConnected: Boolean get() = OpsDeckVpnService.state.value.state == VpnConnectionState.CONNECTED

    override fun holdsAndroidVpn(context: Context): Boolean {
        val own = OpsDeckVpnService.state.value.state
        return (own == VpnConnectionState.CONNECTED || own == VpnConnectionState.CONNECTING) &&
            TunnelRouter.needsTun(AppContainer.get(context).securityPreferences.loadVpnSettings())
    }

    override val localProxy: OwnVpn.LocalProxy?
        get() {
            val snapshot = OpsDeckVpnService.state.value
            if (!isProxyTunnelConnected(snapshot)) return null
            val proxy = OpsDeckVpnService.activeLocalHttpProxy
            return OwnVpn.LocalProxy(proxy.port, proxy.username, proxy.password, proxy.sshUsername, snapshot.sessionId, proxy.restDirect)
        }

    override fun loadEvents(context: Context) = VpnEventTimeline.init(context)

    override fun recentEvents(): List<Pair<Long, String>> =
        VpnEventTimeline.events.value.take(MAX_EVENTS).map { it.timestampMs to "[${it.kind.label}] ${it.profileName} ${it.detail}" }
}

/** True only while a server is in use. Ads only has no proxy for the app, because everything goes direct there. */
internal fun isProxyTunnelConnected(snapshot: VpnRuntimeSnapshot): Boolean =
    snapshot.state == VpnConnectionState.CONNECTED && snapshot.activeProfileId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
