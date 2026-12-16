package com.opsdeck.app.vpn

/**
 * Decides when the tunnel must be re-verified after the underlying transport changes.
 *
 * Two cases trigger a verify: every non-VPN network was lost and one came back (regain), or the primary
 * network changed while the tunnel stayed up (handoff, e.g. Wi-Fi to 5G). Kept free of Android types so the
 * rules run in plain JVM tests. All methods are synchronized because ConnectivityManager callbacks and
 * service start/stop run on different threads.
 */
internal class VpnTransportHandoffTracker {
    private var lastPrimaryHandle: Long? = null
    private var awaitingRegain = false

    /** Forget everything; call when the network callback is (re)registered. */
    @Synchronized
    fun reset() {
        lastPrimaryHandle = null
        awaitingRegain = false
    }

    /** Every underlying network is gone; the next non-empty order is a regain. */
    @Synchronized
    fun onAllNetworksLost() {
        awaitingRegain = true
    }

    /**
     * The underlying network order changed. Returns true when the tunnel should be verified now.
     * [primaryHandle] is the first network's handle, or null when there are no networks.
     */
    @Synchronized
    fun onOrderChanged(primaryHandle: Long?, hasNetworks: Boolean): Boolean {
        val previous = lastPrimaryHandle
        val switched = primaryHandle != null && previous != null && primaryHandle != previous
        if (primaryHandle != null) lastPrimaryHandle = primaryHandle
        if (!hasNetworks) return false
        val verify = awaitingRegain || switched
        if (verify) awaitingRegain = false
        return verify
    }

    @get:Synchronized
    val isAwaitingRegain: Boolean get() = awaitingRegain
}
