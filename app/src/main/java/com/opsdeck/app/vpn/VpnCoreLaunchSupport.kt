package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * Pure pieces of [OpsDeckVpnService]'s tunnel start, split out in 1.0.0-rc.6 so the service file keeps
 * lifecycle orchestration only: the Xray-core config for one start, and the runtime snapshots it publishes.
 */
internal object VpnCoreLaunchSupport {

    /** What the status surfaces show about one tunnel session, shared by its CONNECTING, CONNECTED and ERROR snapshots. */
    data class SessionLabels(
        val profileName: String,
        val profileId: String,
        val routingMode: VpnRoutingMode,
        val adBlockOn: Boolean,
        val adBlockDomainCount: Int,
        val lowPower: Boolean,
        val perAppSummary: String,
        val lanSocksPort: Int = 0,
        val lanHttpPort: Int = 0
    )

    /** Builds the Xray-core JSON for one start: Block Ad Only, Proxy Only, or a full TUN tunnel. */
    fun buildCoreConfigJson(
        isAdBlockOnly: Boolean,
        isProxyOnly: Boolean,
        profile: VpnProfile,
        settings: VpnSettings,
        routingMode: VpnRoutingMode,
        adBlockOn: Boolean,
        hasGeositeDat: Boolean,
        adBlock: VpnServiceRuntimeSupport.AdBlockRuntimeInputs,
        localProxy: OpsDeckVpnService.LocalHttpProxyEndpoint,
        hasGeoipDat: Boolean = hasGeositeDat,
        lanPorts: VpnServiceRuntimeSupport.LanProxyPorts = VpnServiceRuntimeSupport.LanProxyPorts(),
        localSocksPort: Int = 0,
        blockedSitesLogPath: String? = null,
        trafficRoutes: List<TrafficRouteRule> = emptyList()
    ): String = if (isAdBlockOnly) {
        XrayConfigBuilder.buildAdBlockOnlyConfigJson(
            useAdBlockDns = settings.useAdBlockDns,
            customBlockedDomains = settings.customBlockedDomains,
            filterListDomains = adBlock.cachedFilterDomains,
            includeGeositeAds = hasGeositeDat && adBlock.includeGeositeAds,
            includeDefaultDomains = adBlock.hkAdFreeEnabled,
            lowPowerMode = settings.lowPowerBatteryMode,
            tunMtu = settings.tunMtu,
            customAllowedDomains = settings.effectiveAllowedDomains,
            sinkholeGeositeAds = hasGeositeDat && adBlock.includeGeositeAds && adBlock.geositeSinkholeRule != null,
            geositeSinkholeRule = adBlock.geositeSinkholeRule ?: XrayConfigBuilder.GEOSITE_ADS_RULE,
            strictAdBlockDnsGuard = settings.strictAdBlockDnsGuard,
            blockedRegexPatterns = adBlock.blockedRegexPatterns,
            allowLanProxy = lanPorts.isActive,
            lanSocksPort = if (lanPorts.socksPort > 0) lanPorts.socksPort else 10808,
            lanHttpPort = if (lanPorts.httpPort > 0) lanPorts.httpPort else 10809,
            blockedSitesLogPath = blockedSitesLogPath
        )
    } else {
        XrayConfigBuilder.buildXrayConfigJson(
            vlessUri = profile.vlessUri,
            routingMode = routingMode,
            adBlockEnabled = adBlockOn,
            useAdBlockDns = settings.useAdBlockDns,
            customBlockedDomains = settings.customBlockedDomains,
            filterListDomains = adBlock.cachedFilterDomains,
            includeGeositeAds = adBlockOn && hasGeositeDat && adBlock.includeGeositeAds,
            includeDefaultDomains = adBlock.hkAdFreeEnabled,
            lowPowerMode = settings.lowPowerBatteryMode,
            enableTunInbound = !isProxyOnly,
            hasGeoData = hasGeositeDat,
            tunMtu = settings.tunMtu,
            cdnAddressOverride = profile.cdnAddressOverride,
            cdnPortOverride = profile.cdnPortOverride,
            localHttpProxyPort = localProxy.port,
            localHttpProxyUser = localProxy.username,
            localHttpProxyPassword = localProxy.password,
            localSshProxyUser = localProxy.sshUsername,
            localSocksProxyPort = if (localSocksPort > 0) localSocksPort else VpnServiceRuntimeSupport.selectLocalSocksPort(isProxyOnly, lanPorts.portSet + localProxy.port),
            hasGeoIpData = hasGeoipDat,
            bypassGeoIpCountries = settings.bypassGeoIpCountries,
            customAllowedDomains = settings.effectiveAllowedDomains,
            sinkholeGeositeAds = adBlockOn && hasGeositeDat && adBlock.includeGeositeAds && adBlock.geositeSinkholeRule != null,
            geositeSinkholeRule = adBlock.geositeSinkholeRule ?: XrayConfigBuilder.GEOSITE_ADS_RULE,
            strictAdBlockDnsGuard = settings.strictAdBlockDnsGuard,
            blockedRegexPatterns = if (adBlockOn) adBlock.blockedRegexPatterns else emptyList(),
            cnAllowedDomains = adBlock.cnAllowedDomains,
            aiAllowedDomains = adBlock.aiAllowedDomains,
            trafficRoutes = trafficRoutes,
            restDirect = settings.sendsRestDirect,
            routeProbeUrl = settings.probeTestUrl.ifBlank { XrayConfigBuilder.DEFAULT_ROUTE_PROBE_URL },
            allowLanProxy = lanPorts.isActive,
            lanSocksPort = if (lanPorts.socksPort > 0) lanPorts.socksPort else 10808,
            lanHttpPort = if (lanPorts.httpPort > 0) lanPorts.httpPort else 10809,
            blockedSitesLogPath = blockedSitesLogPath
        )
    }

    private val REFUSED_ROUTE_SERVER = Regex("outbound config with tag (${TrafficRouteTags.PREFIX}s-[0-9a-f]{8})")

    /**
     * The outbound of the route server that [error] of the core names, or null when it is about something else. The core
     * refuses the whole configuration for one server, so such a one is left out, or a bad backup would keep the VPN off.
     */
    fun refusedRouteServer(routes: List<TrafficRouteRule>, error: Throwable?): String? =
        REFUSED_ROUTE_SERVER.find(error?.message.orEmpty())?.groupValues?.get(1)
            ?.takeIf { tag -> routes.any { route -> (route.exit as? RouteExit.Servers)?.servers.orEmpty().any { it.tag == tag } } }

    fun withoutServer(routes: List<TrafficRouteRule>, tag: String): List<TrafficRouteRule> = routes.map { route ->
        val exit = route.exit
        if (exit is RouteExit.Servers) route.copy(exit = exit.copy(servers = exit.servers.filter { it.tag != tag })) else route
    }

    /**
     * Starts the core, again without a server of a route each time it refuses one. The core reads all outbounds before it
     * touches the interface, so that one can be used again. Returns the routes it runs with too.
     */
    suspend fun startWithoutRefusedServers(
        routes: List<TrafficRouteRule>,
        profiles: List<VpnProfile>,
        start: suspend (List<TrafficRouteRule>) -> Result<Unit>
    ): Pair<Result<Unit>, List<TrafficRouteRule>> {
        var current = routes
        while (true) {
            val result = start(current)
            val refused = refusedRouteServer(current, result.exceptionOrNull())
            if (refused == null || !currentCoroutineContext().isActive) return result to current
            current = withoutServer(current, refused)
            SafeLog.w("VpnCoreLaunchSupport", "Left out a server of a route: ${result.exceptionOrNull()?.message}")
            val name = profiles.find { TrafficRouteTags.serverTag(it.id) == refused }?.name.orEmpty()
            VpnEventTimeline.record(VpnEventKind.ERROR, name, "Xray refuses the settings of this server, going on without it")
        }
    }

    /** CONNECTING snapshot published before the core starts. */
    fun connectingSnapshot(labels: SessionLabels): VpnRuntimeSnapshot =
        labelled(labels, VpnConnectionState.CONNECTING, "Starting Xray-core (${labels.profileName})…")

    /** ERROR snapshot that keeps the session labels (core missing, core start failed). */
    fun errorSnapshot(labels: SessionLabels, statusMessage: String): VpnRuntimeSnapshot =
        labelled(labels, VpnConnectionState.ERROR, statusMessage)

    /** Android's "Block connections without VPN" also blocks the apps that were taken out of the VPN. */
    fun lockdownNote(isLockedDown: Boolean, settings: VpnSettings): String =
        if (isLockedDown && settings.perAppMode != PerAppProxyMode.ALL_APPS) {
            " · Apps outside the VPN have no internet: \"Block connections without VPN\" is on in Android"
        } else {
            ""
        }

    /** ERROR snapshot that names only the profile (bad link, tunnel exception). */
    fun profileErrorSnapshot(profile: VpnProfile, statusMessage: String): VpnRuntimeSnapshot =
        VpnRuntimeSnapshot(
            state = VpnConnectionState.ERROR,
            activeProfileName = profile.name,
            activeProfileId = profile.id,
            statusMessage = statusMessage,
            coreVersion = XrayCoreBridge.coreVersion()
        )

    /** Status line shown while connected, e.g. "Connected · Global · AdBlock ON". */
    fun connectedStatusMessage(
        isAdBlockOnly: Boolean,
        isProxyOnly: Boolean,
        routingMode: VpnRoutingMode,
        adBlockOn: Boolean,
        lowPower: Boolean,
        lanHttpPort: Int = 0,
        proxySocksPort: Int = 10808,
        proxyHttpPort: Int = 10809,
        restDirect: Boolean = false
    ): String = buildString {
        if (isAdBlockOnly) {
            append("Ads only · Direct internet (no VPN proxy)")
        } else {
            append(if (isProxyOnly) "Proxy Only (:$proxySocksPort/:$proxyHttpPort) · " else "Connected · ")
            append(if (restDirect) "Chosen routes only" else routingMode.label)
            if (adBlockOn) append(" · AdBlock ON")
            if (lowPower) append(" · Low Power")
        }
        if (lanHttpPort > 0) append(" · LAN :$lanHttpPort")
    }

    /** CONNECTED snapshot for a tunnel session that just started. */
    fun connectedSnapshot(
        labels: SessionLabels,
        statusMessage: String,
        nowMs: Long,
        initialMeasuredDelay: Long,
        switchRule: VpnServerSwitchRule,
        switchReason: String,
        isAdBlockOnly: Boolean,
        sessionId: Long
    ): VpnRuntimeSnapshot = labelled(labels, VpnConnectionState.CONNECTED, statusMessage).copy(
        connectedSinceMs = nowMs,
        lastDelayMs = if (initialMeasuredDelay > 0L) initialMeasuredDelay else -1L,
        switchRule = switchRule,
        lastSwitchReason = switchReason,
        lastAutoCheckMs = if (initialMeasuredDelay != -1L) nowMs else 0L,
        health = if (isAdBlockOnly) VpnHealth.OK else VpnHealth.VERIFYING,
        sessionId = sessionId
    )

    private fun labelled(labels: SessionLabels, state: VpnConnectionState, statusMessage: String) =
        VpnRuntimeSnapshot(
            state = state,
            activeProfileName = labels.profileName,
            activeProfileId = labels.profileId,
            routingMode = labels.routingMode,
            adBlockEnabled = labels.adBlockOn,
            adBlockDomainCount = labels.adBlockDomainCount,
            lowPowerBatteryMode = labels.lowPower,
            perAppSummary = labels.perAppSummary,
            statusMessage = statusMessage,
            coreVersion = XrayCoreBridge.coreVersion(),
            lanSocksPort = labels.lanSocksPort,
            lanHttpPort = labels.lanHttpPort
        )
}
