package com.opsdeck.app.model

import com.opsdeck.app.config.AppCatalog
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState

/** The ways to a server as [SshRoutingPolicy] orders them, for the routing mode and the VPN state of this moment. */
internal object SshRoutes {
    fun hostsOf(
        node: FleetNode,
        appVpnConnected: Boolean = runCatching { OpsDeckVpnService.state.value.state == VpnConnectionState.CONNECTED }.getOrDefault(false)
    ): List<String> = SshRoutingPolicy.candidateHostsForNode(node, SshRuntimeContext.routingMode, appVpnConnected)

    fun portsOf(node: FleetNode, host: String): List<Int> =
        SshRoutingPolicy.candidatePortsForNode(node, host, AppCatalog.current.nodes.tailscalePort22FallbackHosts)

    fun endpointsOf(node: FleetNode): List<SshEndpoint> =
        hostsOf(node).flatMap { host -> portsOf(node, host).map { port -> SshEndpoint(host, port) } }
}
