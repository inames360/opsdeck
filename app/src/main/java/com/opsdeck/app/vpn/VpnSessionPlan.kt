package com.opsdeck.app.vpn

import android.content.Context

/** Everything a start of the core needs, ready before the running connection ends. */
internal class PreparedSession(
    val endpoints: VpnServiceRuntimeSupport.SessionProxyEndpoints,
    val localProxy: OpsDeckVpnService.LocalHttpProxyEndpoint,
    val trafficRoutes: List<TrafficRouteRule>,
    val config: String
)

/**
 * Builds the configuration of one connection. Reading the ad lists and the installed apps takes a second or more, and
 * the traffic of all apps waits from the end of the old core until the new one runs, so this is done before.
 */
internal class VpnSessionPlan(
    private val context: Context,
    private val settings: VpnSettings,
    private val profile: VpnProfile,
    private val routingMode: VpnRoutingMode,
    private val adBlockOn: Boolean,
    private val isAdBlockOnly: Boolean,
    private val isProxyOnly: Boolean
) {
    private val hasGeositeDat = hasData("geosite.dat")
    private val hasGeoipDat = hasData("geoip.dat")

    /** [ownPorts]: still used by the running connection, free again when its core has ended. */
    fun prepare(adBlock: VpnServiceRuntimeSupport.AdBlockRuntimeInputs, ownPorts: Set<Int>): PreparedSession {
        val endpoints = VpnServiceRuntimeSupport.allocateSessionProxyEndpoints(settings.allowLanProxy, isAdBlockOnly, isProxyOnly, ownPorts)
        val localProxy = endpoints.localHttp.copy(restDirect = !isAdBlockOnly && settings.sendsRestDirect)
        val routes = if (isAdBlockOnly) emptyList() else settings.trafficRouteRules(context, profile, hasTun = !isProxyOnly)
        return PreparedSession(endpoints, localProxy, routes, configJson(adBlock, endpoints, localProxy, routes))
    }

    /** The core that ended may keep its ports when it hangs. Then this makes a configuration with other ones. */
    fun withFreePorts(prepared: PreparedSession): PreparedSession =
        if (isAdBlockOnly || VpnServiceRuntimeSupport.areFree(prepared.endpoints)) prepared else prepare(readAdBlock(), emptySet())

    /** The same connection with other [routes]: a server of a route was refused. */
    fun configWith(prepared: PreparedSession, routes: List<TrafficRouteRule>): String =
        if (routes === prepared.trafficRoutes) prepared.config else configJson(readAdBlock(), prepared.endpoints, prepared.localProxy, routes)

    fun readAdBlock(): VpnServiceRuntimeSupport.AdBlockRuntimeInputs =
        VpnServiceRuntimeSupport.resolveAdBlockRuntimeInputs(context, settings, adBlockOn)

    private fun configJson(
        adBlock: VpnServiceRuntimeSupport.AdBlockRuntimeInputs,
        endpoints: VpnServiceRuntimeSupport.SessionProxyEndpoints,
        localProxy: OpsDeckVpnService.LocalHttpProxyEndpoint,
        routes: List<TrafficRouteRule>
    ) = VpnCoreLaunchSupport.buildCoreConfigJson(
        isAdBlockOnly = isAdBlockOnly,
        isProxyOnly = isProxyOnly,
        profile = profile,
        settings = settings,
        routingMode = routingMode,
        adBlockOn = adBlockOn,
        hasGeositeDat = hasGeositeDat,
        adBlock = adBlock,
        localProxy = localProxy,
        hasGeoipDat = hasGeoipDat,
        lanPorts = endpoints.lanPorts,
        localSocksPort = endpoints.localSocksPort,
        blockedSitesLogPath = BlockedSiteLog.sessionLogPath(context, blocksAds = isAdBlockOnly || adBlockOn, usesServers = !isAdBlockOnly),
        trafficRoutes = routes
    )

    private fun hasData(name: String) = java.io.File(context.filesDir, name).let { it.exists() && it.length() > 0L }
}
