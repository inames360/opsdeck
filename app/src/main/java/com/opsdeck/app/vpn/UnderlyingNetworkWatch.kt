package com.opsdeck.app.vpn

import android.net.ConnectivityManager
import android.net.Network

/**
 * Watches the network below the VPN while a connection runs and tells [TunnelController] when it is lost or another one,
 * so that the connection is tested again.
 */
internal class UnderlyingNetworkWatch(
    private val connectivityManager: () -> ConnectivityManager?,
    /** Tells Android which network the tunnel uses now. */
    private val applyNetworks: (Array<Network>?) -> Unit,
    /** What is known now, see [TunnelController.isOnline]. */
    private val isOnline: () -> Boolean,
    private val onEvent: (TunnelEvent) -> Unit
) {
    /** Regain and Wi-Fi/cellular handoff detection; decides when the tunnel is re-verified. */
    private val handoffTracker = VpnTransportHandoffTracker()

    @Volatile
    private var monitor: VpnNetworkMonitor? = null

    /** Without a network a test would only measure our own outage. */
    fun hasNetworkNow(): Boolean {
        val manager = connectivityManager() ?: return true
        return runCatching { manager.activeNetwork != null }.getOrDefault(true)
    }

    fun isPrimaryValidated(): Boolean = monitor?.isPrimaryValidated() ?: true

    fun snapshotNetworks(): Array<Network>? = monitor?.snapshotNetworks()

    fun start() {
        stop()
        handoffTracker.reset()
        val cm = connectivityManager() ?: return
        // Started without a network (boot, airplane mode): the first one that appears must be checked like a regained one
        if (!hasNetworkNow()) {
            handoffTracker.onAllNetworksLost()
            // Lost since the core started
            if (isOnline()) report(TunnelEvent.NetworkLost)
        }
        monitor = VpnNetworkMonitor(connectivityManager = cm, onOrderChanged = ::onOrderChanged, onNetworkLost = ::onNetworkLost).also { it.start() }
    }

    fun stop() {
        monitor?.stop()
        monitor = null
    }

    private fun onOrderChanged(networks: Array<Network>?) {
        applyNetworks(networks)
        val hasNetworks = !networks.isNullOrEmpty()
        // Transport regained or handed off (e.g. Wi-Fi <-> 5G): clear pre-handoff proof-of-life and re-verify
        val isAnother = handoffTracker.onOrderChanged(networks?.firstOrNull()?.networkHandle, hasNetworks)
        if (isAnother || (hasNetworks && !isOnline())) report(TunnelEvent.NetworkChanged)
    }

    private fun onNetworkLost() {
        handoffTracker.onAllNetworksLost()
        report(TunnelEvent.NetworkLost)
        VpnEventTimeline.record(
            kind = VpnEventKind.NETWORK_DROP,
            profileName = OpsDeckVpnService.state.value.activeProfileName,
            detail = "Underlying transport lost"
        )
    }

    private fun report(event: TunnelEvent) {
        // Traffic from before proves nothing about the network now
        XrayCoreBridge.clearRecentProxyActivity()
        onEvent(event)
    }
}
