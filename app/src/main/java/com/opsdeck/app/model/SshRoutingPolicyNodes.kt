package com.opsdeck.app.model

/**
 * [FleetNode] overloads for the pure [SshRoutingPolicy] that lives in `:core:ssh`, which has no app model types.
 */
fun SshRoutingPolicy.candidateHostsForNode(
    node: FleetNode,
    routingMode: String,
    appVpnConnected: Boolean
): List<String> = candidateHosts(node.tailscaleIp, node.publicIp, routingMode, appVpnConnected)

fun SshRoutingPolicy.candidatePortsForNode(
    node: FleetNode,
    host: String,
    tailscalePort22FallbackHosts: Collection<String>
): List<Int> = candidatePorts(node.hostname, node.tailscaleIp, node.sshPort, host, tailscalePort22FallbackHosts)
