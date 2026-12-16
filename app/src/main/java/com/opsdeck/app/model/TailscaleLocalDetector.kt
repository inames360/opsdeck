package com.opsdeck.app.model

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

/**
 * Reads Tailscale's state from Android's public network APIs only: package presence (QUERY_ALL_PACKAGES) and the
 * active VPN's addresses, routes and DNS search domains (ACCESS_NETWORK_STATE). No Tailscale API key is needed.
 */
object TailscaleLocalDetector {
    private const val TAG = "TailscaleLocal"

    fun isInstalled(context: Context): Boolean {
        val pm = context.packageManager
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(TailscaleStatusParser.TAILSCALE_PACKAGE, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(TailscaleStatusParser.TAILSCALE_PACKAGE, 0)
            }
        }.isSuccess
    }

    /** Every VPN network this app can see. Only the VPN that covers this app is visible, and Android allows one. */
    @Suppress("DEPRECATION")
    fun vpnLinks(context: Context): List<VpnLinkSnapshot> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
        return try {
            cm.allNetworks.mapNotNull { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                val lp = cm.getLinkProperties(network) ?: return@mapNotNull null
                VpnLinkSnapshot(
                    addresses = lp.linkAddresses.mapNotNull { it.address?.hostAddress?.substringBefore('%') },
                    routes = lp.routes.mapNotNull { route ->
                        route.destination?.let { "${it.address.hostAddress}/${it.prefixLength}" }
                    },
                    domains = lp.domains
                )
            }
        } catch (e: SecurityException) {
            SafeLog.w(TAG, "VPN network read denied", e)
            emptyList()
        }
    }

    fun read(context: Context, opsDeckVpnActive: Boolean): TailscaleLocalStatus =
        TailscaleStatusParser.evaluate(
            installed = isInstalled(context),
            vpnLinks = vpnLinks(context),
            opsDeckVpnActive = opsDeckVpnActive
        )
}
