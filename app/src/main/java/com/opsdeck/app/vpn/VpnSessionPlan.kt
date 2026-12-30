package com.opsdeck.app.vpn

import android.content.Context

/** The servers of one core besides the main one: those of the [routes] and the [backups] that can take over from it. */
internal class LoadedServers(val routes: List<TrafficRouteRule>, val backups: List<VpnProfile>) {
    val standby: List<RouteServer> get() = backups.map { it.asStandby() }

    fun without(tag: String) =
        LoadedServers(VpnCoreLaunchSupport.withoutServer(routes, tag), backups.filter { TrafficRouteTags.serverTag(it.id) != tag })
}

/** Everything a start of the core needs, ready before the running connection ends. */
internal class PreparedSession(
    val endpoints: VpnServiceRuntimeSupport.SessionProxyEndpoints,
    val localProxy: OpsDeckVpnService.LocalHttpProxyEndpoint,
    val servers: LoadedServers,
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
    private val isProxyOnly: Boolean,
    /** Servers to load next to [profile], see [MainServerSwitch]. */
    private val backups: List<VpnProfile> = emptyList()
) {
    private val hasGeositeDat = hasData("geosite.dat")
    private val hasGeoipDat = hasData("geoip.dat")

    /** [ownPorts]: still used by the running connection, free again when its core has ended. */
    fun prepare(adBlock: VpnServiceRuntimeSupport.AdBlockRuntimeInputs, ownPorts: Set<Int>): PreparedSession {
        val endpoints = VpnServiceRuntimeSupport.allocateSessionProxyEndpoints(settings.allowLanProxy, isAdBlockOnly, isProxyOnly, ownPorts)
        val localProxy = endpoints.localHttp.copy(restDirect = !isAdBlockOnly && settings.sendsRestDirect)
        val routes = if (isAdBlockOnly) emptyList() else settings.trafficRouteRules(context, profile, hasTun = !isProxyOnly)
        // Without a login the app cannot reach the core to change anything
        val servers = LoadedServers(routes, if (localProxy.username.isEmpty()) emptyList() else backups)
        return PreparedSession(endpoints, localProxy, servers, configJson(adBlock, endpoints, localProxy, servers))
    }

    /** The core that ended may keep its ports when it hangs. Then this makes a configuration with other ones. */
    fun withFreePorts(prepared: PreparedSession): PreparedSession =
        if (isAdBlockOnly || VpnServiceRuntimeSupport.areFree(prepared.endpoints)) prepared else prepare(readAdBlock(), emptySet())

    /** The same connection with other [servers]: one of them was refused. */
    fun configWith(prepared: PreparedSession, servers: LoadedServers): String =
        if (servers === prepared.servers) prepared.config else configJson(readAdBlock(), prepared.endpoints, prepared.localProxy, servers)

    fun readAdBlock(): VpnServiceRuntimeSupport.AdBlockRuntimeInputs =
        VpnServiceRuntimeSupport.resolveAdBlockRuntimeInputs(context, settings, adBlockOn)

    private fun configJson(
        adBlock: VpnServiceRuntimeSupport.AdBlockRuntimeInputs,
        endpoints: VpnServiceRuntimeSupport.SessionProxyEndpoints,
        localProxy: OpsDeckVpnService.LocalHttpProxyEndpoint,
        servers: LoadedServers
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
        trafficRoutes = servers.routes,
        standby = servers.standby
    )

    private fun hasData(name: String) = java.io.File(context.filesDir, name).let { it.exists() && it.length() > 0L }
}
