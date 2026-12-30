package com.opsdeck.app.model

import com.opsdeck.app.model.RealNetworkProbeEngine.validatePingSanity

/** How far away a node is, for the check that also reads its numbers. */
internal object NodePing {
    /** [ms] is -1 when nothing believable was measured. [route] is null when no route is known now. */
    class Result(val ms: Int, val route: String?)

    /**
     * The time that opening the command took on the SSH session, which is one round trip. Only without one this opens
     * another connection to the SSH port: that costs time and battery, and the server writes a line into its log.
     */
    suspend fun measure(node: FleetNode): Result = overSsh(node) ?: overNewConnection(node)

    internal fun overSsh(node: FleetNode): Result? {
        val host = SshEngine.pool.connectionStatus(node)?.takeIf { it.state == SshConnectionState.CONNECTED }
            ?.endpoint?.substringBeforeLast(':') ?: return null
        val ms = SshEngine.pool.roundTrips.lastMs(node) ?: return null
        val route = if (host == node.tailscaleIp || RealNetworkProbeEngine.isTailscaleCgnatIp(host)) "Tailscale" else "Public IP"
        return if (validatePingSanity(node, ms, route, host)) Result(ms.toInt(), route) else null
    }

    private suspend fun overNewConnection(node: FleetNode): Result {
        val (isOpen, ms, route) = RealNetworkProbeEngine.probeBestRoute(node, 2000)
        val before = node.networkSpeed
        return Result(
            ms = when {
                isOpen && ms > 0 && validatePingSanity(node, ms, route) -> ms.toInt()
                route.contains("Suspicious", ignoreCase = true) -> -1
                before.pingMs > 0 && validatePingSanity(node, before.pingMs.toLong(), before.lastMeasuredRoute) -> before.pingMs
                else -> -1
            },
            route = route.takeIf { isOpen }
        )
    }
}
