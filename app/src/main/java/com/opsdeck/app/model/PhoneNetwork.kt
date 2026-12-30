package com.opsdeck.app.model

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.util.Collections
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/** Whether the phone has a network of its own. A VPN alone does not count: nothing carries it. */
internal object PhoneNetwork {
    private const val TAG = "PhoneNetwork"

    /** The state now, then each change. Android reports the changes, so waiting costs nothing. True when it cannot be known. */
    fun isOnline(context: Context?): Flow<Boolean> {
        val manager = context?.applicationContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return flowOf(true)
        return flow {
            emit(hasNetwork(manager))
            // Reports the networks that are there already first, so none is missed in between
            emitAll(changes(manager))
        }.distinctUntilChanged()
    }

    @Suppress("DEPRECATION")
    private fun hasNetwork(manager: ConnectivityManager): Boolean = try {
        manager.allNetworks.any { network ->
            val capabilities = manager.getNetworkCapabilities(network)
            capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    } catch (e: SecurityException) {
        SafeLog.w(TAG, "allNetworks", e)
        true
    }

    private fun changes(manager: ConnectivityManager): Flow<Boolean> = callbackFlow {
        val networks = Collections.synchronizedSet(HashSet<Network>())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networks.add(network)
                trySend(true)
            }

            override fun onLost(network: Network) {
                networks.remove(network)
                trySend(networks.isNotEmpty())
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val isRegistered = try {
            manager.registerNetworkCallback(request, callback)
            true
        } catch (e: RuntimeException) {
            SafeLog.w(TAG, "registerNetworkCallback", e)
            trySend(true)
            false
        }
        awaitClose {
            if (isRegistered) manager.unregisterNetworkCallback(callback)
        }
    }
}
