package com.opsdeck.app.vpn

import android.net.ConnectivityManager
import android.net.Network

/**
 * What [OpsDeckVpnService] knows about the network below the VPN while a connection runs: whether there is one, and
 * when it changed, so that the connection is tested again.
 */
internal class UnderlyingNetworkWatch(
    private val connectivityManager: () -> ConnectivityManager?,
    /** Tells Android which network the tunnel uses now. */
    private val applyNetworks: (Array<Network>?) -> Unit,
    private val wakeChecks: () -> Unit
) {
    /** Regain and Wi-Fi/cellular handoff detection; decides when the tunnel is re-verified. */
    private val handoffTracker = VpnTransportHandoffTracker()

    @Volatile
    private var monitor: VpnNetworkMonitor? = null

    /** False while no underlying (non-VPN) network exists: probes would only measure our own outage. */
    @Volatile
    var isAvailable: Boolean = true
        private set

    /** Set by a change until the checks have seen it. */
    @Volatile
    var hasDropped: Boolean = false

    private val changes = java.util.concurrent.atomic.AtomicLong(0L)

    /** Another value after each change: what a test found out before is about another network. */
    val epoch: Long get() = changes.get()

    fun isPrimaryValidated(): Boolean = monitor?.isPrimaryValidated() ?: true

    fun snapshotNetworks(): Array<Network>? = monitor?.snapshotNetworks()

    fun start() {
        stop()
        handoffTracker.reset()
        val cm = connectivityManager() ?: return
        isAvailable = runCatching { cm.activeNetwork != null }.getOrDefault(true)
        // Started without a network (boot, airplane mode): the first one that appears must be checked like a regained one
        if (!isAvailable) handoffTracker.onAllNetworksLost()
        monitor = VpnNetworkMonitor(connectivityManager = cm, onOrderChanged = ::onOrderChanged, onNetworkLost = ::onNetworkLost).also { it.start() }
    }

    fun stop() {
        monitor?.stop()
        monitor = null
    }

    private fun onOrderChanged(networks: Array<Network>?) {
        applyNetworks(networks)
        val hasNetworks = !networks.isNullOrEmpty()
        if (hasNetworks) isAvailable = true
        // Transport regained or handed off (e.g. Wi-Fi <-> 5G): clear pre-handoff proof-of-life and re-verify
        if (handoffTracker.onOrderChanged(networks?.firstOrNull()?.networkHandle, hasNetworks)) onChanged()
    }

    private fun onNetworkLost() {
        isAvailable = false
        handoffTracker.onAllNetworksLost()
        onChanged()
        VpnEventTimeline.record(
            kind = VpnEventKind.NETWORK_DROP,
            profileName = OpsDeckVpnService.state.value.activeProfileName,
            detail = "Underlying transport lost"
        )
    }

    private fun onChanged() {
        XrayCoreBridge.clearRecentProxyActivity()
        changes.incrementAndGet()
        hasDropped = true
        wakeChecks()
    }
}
