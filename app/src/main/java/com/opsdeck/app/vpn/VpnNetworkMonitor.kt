package com.opsdeck.app.vpn

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.opsdeck.app.model.SafeLog

/**
 * Extracted underlying-network tracker for [OpsDeckVpnService].
 *
 * Maintains a validated, active-network-first ordered list of non-VPN transports and invokes
 * [onOrderChanged] only when the ordered network list actually changes, avoiding Binder IPC
 * spam during frequent Wi-Fi/cellular RSSI capability callbacks.
 */
internal class VpnNetworkMonitor(
    private val connectivityManager: ConnectivityManager?,
    private val onOrderChanged: (Array<Network>?) -> Unit,
    private val onNetworkLost: () -> Unit
) {
    private val lock = Any()
    private val trackedNetworks = LinkedHashSet<Network>()
    private val validatedNetworks = HashSet<Network>()
    private val captivePortalNetworks = HashSet<Network>()
    private var lastAppliedOrder: List<Network>? = null
    @Volatile
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    fun snapshotNetworks(): Array<Network>? = synchronized(lock) {
        trackedNetworks.toTypedArray().takeIf { it.isNotEmpty() }
    }

    fun start() {
        stop()
        val cm = connectivityManager ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return
                val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                val captive = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
                synchronized(lock) {
                    if (activeCallback !== this) return
                    trackedNetworks.add(network)
                    if (validated) validatedNetworks.add(network) else validatedNetworks.remove(network)
                    if (captive) captivePortalNetworks.add(network) else captivePortalNetworks.remove(network)
                }
                applyIfChanged(cm, this)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                val validated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val captive = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
                val statusChanged = synchronized(lock) {
                    if (activeCallback !== this || network !in trackedNetworks) return
                    val wasValidated = network in validatedNetworks
                    val wasCaptive = network in captivePortalNetworks
                    if (validated == wasValidated && captive == wasCaptive) false else {
                        if (validated) validatedNetworks.add(network) else validatedNetworks.remove(network)
                        if (captive) captivePortalNetworks.add(network) else captivePortalNetworks.remove(network)
                        true
                    }
                }
                if (statusChanged) {
                    applyIfChanged(cm, this)
                }
            }

            override fun onLost(network: Network) {
                val (wasTracked, allLost) = synchronized(lock) {
                    if (activeCallback !== this) return
                    captivePortalNetworks.remove(network)
                    evaluateNetworkLoss(trackedNetworks, validatedNetworks, network)
                }
                if (!wasTracked) return
                if (allLost) {
                    onNetworkLost()
                }
                applyIfChanged(cm, this)
            }
        }

        synchronized(lock) {
            trackedNetworks.clear()
            validatedNetworks.clear()
            captivePortalNetworks.clear()
            lastAppliedOrder = null
            runCatching {
                cm.registerNetworkCallback(req, cb)
                activeCallback = cb
            }.onFailure { err ->
                activeCallback = null
                SafeLog.w(TAG, "registerNetworkCallback skipped: ${err.message}")
            }
        }
    }

    fun stop() {
        val cb = synchronized(lock) {
            trackedNetworks.clear()
            validatedNetworks.clear()
            captivePortalNetworks.clear()
            lastAppliedOrder = null
            val current = activeCallback ?: return
            activeCallback = null
            current
        }
        val cm = connectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun applyIfChanged(cm: ConnectivityManager, sourceCb: ConnectivityManager.NetworkCallback) {
        val netsToApply: Array<Network>?
        val changed: Boolean
        synchronized(lock) {
            if (activeCallback !== sourceCb) return
            val primaryActive = runCatching { cm.activeNetwork }.getOrNull()
            val ordered = computeOrderedNetworks(trackedNetworks, primaryActive, validatedNetworks, captivePortalNetworks)
            changed = ordered != lastAppliedOrder
            if (changed) {
                lastAppliedOrder = ordered
            }
            // Only the primary (default) transport is handed to setUnderlyingNetworks: listing a background
            // cellular network too would make the VPN inherit "metered" while the phone is on Wi-Fi.
            netsToApply = ordered?.take(1)?.toTypedArray()
        }
        if (changed) {
            onOrderChanged(netsToApply)
        }
    }

    companion object {
        private const val TAG = "VpnNetworkMonitor"

        /**
         * Pure-JVM testable ordering policy:
         * 1) system [activeNetwork] first,
         * 2) [validated] networks next,
         * 3) remaining unvalidated networks last.
         */
        internal fun <T> computeOrderedNetworks(
            tracked: Collection<T>,
            activeNetwork: T?,
            validated: Set<T>,
            captivePortals: Set<T> = emptySet()
        ): List<T>? {
            if (tracked.isEmpty()) return null
            return tracked.sortedWith(
                compareByDescending<T> { it !in captivePortals }
                    .thenByDescending { it == activeNetwork }
                    .thenByDescending { it in validated }
            )
        }

        /**
         * Pure-JVM testable network-loss transition: returns `(wasTracked, allLost)` so
         * untracked or secondary transport drops never falsely mark the device offline.
         */
        internal fun <T> evaluateNetworkLoss(
            tracked: MutableSet<T>,
            validated: MutableSet<T>,
            lost: T
        ): Pair<Boolean, Boolean> {
            val wasTracked = tracked.remove(lost)
            validated.remove(lost)
            return wasTracked to tracked.isEmpty()
        }
    }
}
