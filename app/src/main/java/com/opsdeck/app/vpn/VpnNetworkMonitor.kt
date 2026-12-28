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
    @Volatile
    private var activeDefaultCallback: ConnectivityManager.NetworkCallback? = null

    fun snapshotNetworks(): Array<Network>? = synchronized(lock) {
        lastAppliedOrder?.take(1)?.toTypedArray()?.takeIf { it.isNotEmpty() }
    }

    fun isPrimaryValidated(): Boolean = synchronized(lock) {
        val primary = lastAppliedOrder?.firstOrNull() ?: return@synchronized true
        primary in validatedNetworks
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

        val registered = synchronized(lock) {
            trackedNetworks.clear()
            validatedNetworks.clear()
            captivePortalNetworks.clear()
            lastAppliedOrder = null
            runCatching {
                cm.registerNetworkCallback(req, cb)
                activeCallback = cb
                true
            }.onFailure { err ->
                activeCallback = null
                SafeLog.w(TAG, "registerNetworkCallback skipped: ${err.message}")
            }.getOrDefault(false)
        }
        if (registered) {
            val defaultCb = object : ConnectivityManager.NetworkCallback() {
                private var seen: Pair<Network, Boolean>? = null

                override fun onAvailable(network: Network) {
                    applyIfChanged(cm, cb)
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                    // Comes with every change of the signal strength too
                    val now = network to networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (now == seen) return
                    seen = now
                    applyIfChanged(cm, cb)
                }

                override fun onLost(network: Network) {
                    applyIfChanged(cm, cb)
                }
            }
            synchronized(lock) {
                if (activeCallback === cb) {
                    runCatching {
                        cm.registerDefaultNetworkCallback(defaultCb)
                        activeDefaultCallback = defaultCb
                    }.onFailure { err ->
                        activeDefaultCallback = null
                        SafeLog.w(TAG, "registerDefaultNetworkCallback skipped: ${err.message}")
                    }
                }
            }
        }
    }

    fun stop() {
        val (cb, defaultCb) = synchronized(lock) {
            trackedNetworks.clear()
            validatedNetworks.clear()
            captivePortalNetworks.clear()
            lastAppliedOrder = null
            val current = activeCallback
            val currentDefault = activeDefaultCallback
            activeCallback = null
            activeDefaultCallback = null
            current to currentDefault
        }
        val cm = connectivityManager ?: return
        if (defaultCb != null) runCatching { cm.unregisterNetworkCallback(defaultCb) }
        if (cb != null) runCatching { cm.unregisterNetworkCallback(cb) }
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

        fun resolveCurrentPrimaryNetworks(
            cm: ConnectivityManager?,
            fallback: Array<Network>? = null
        ): Array<Network>? {
            val active = runCatching { cm?.activeNetwork }.getOrNull()
            val caps = active?.let { runCatching { cm?.getNetworkCapabilities(it) }.getOrNull() }
            if (active != null && caps != null &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
            ) {
                return arrayOf(active)
            }
            return fallback
        }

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
