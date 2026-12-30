package com.opsdeck.app.model

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.TunnelRouter
import com.opsdeck.app.vpn.VpnConnectionState
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Tells "the server is down" from "this phone could not get there", because only the first one is an alarm. */
object OutagePolicy {
    /** [FleetNode.status] of a node that can only be reached through Tailscale while the phone is not in it. */
    const val OUT_OF_REACH = "out_of_reach"

    /** Longer than the pause after a failed login (see SshConnectionManager), or the second try would not run. */
    const val SECOND_TRY_AFTER_MS = 8_000L
    /** Nobody waits for the answer in the background, so a tunnel or a lift may take a little longer. */
    const val BACKGROUND_SECOND_TRY_AFTER_MS = 30_000L
    private const val CHECKS_AT_ONCE = 4

    /** All addresses lead through Tailscale, and it is not on. OpsDeck's own VPN turns it off on Android. */
    internal fun isOutOfReach(addresses: List<String>, tailscaleIp: String, hasTailscale: Boolean): Boolean =
        !hasTailscale && addresses.isNotEmpty() && addresses.all { it.equals(tailscaleIp, ignoreCase = true) }

    internal fun hasTailscale(context: Context): Boolean {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val capabilities = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) return false
        val own = OpsDeckVpnService.state.value.state
        return !((own == VpnConnectionState.CONNECTED || own == VpnConnectionState.CONNECTING) &&
            TunnelRouter.needsTun(AppContainer.get(context).securityPreferences.loadVpnSettings()))
    }

    fun needsSecondTry(before: FleetNode, after: FleetNode): Boolean =
        before.status.equals("online", ignoreCase = true) && after.status.equals("offline", ignoreCase = true)

    /** A node that was fine [before] and is gone [after] one check gets a second one. A phone loses single connections. */
    suspend fun withSecondTry(
        before: List<FleetNode>,
        after: List<FleetNode>,
        waitMs: Long = SECOND_TRY_AFTER_MS,
        check: suspend (FleetNode) -> FleetNode
    ): List<FleetNode> {
        val earlier = before.associateBy { it.hostname.lowercase() }
        val lost = after.filter { node -> earlier[node.hostname.lowercase()]?.let { needsSecondTry(it, node) } == true }
        if (lost.isEmpty()) return after
        delay(waitMs)
        val gate = Semaphore(CHECKS_AT_ONCE)
        val again = coroutineScope {
            lost.map { node -> async { gate.withPermit { check(node) } } }.awaitAll()
        }.associateBy { it.hostname.lowercase() }
        return after.map { again[it.hostname.lowercase()] ?: it }
    }
}
