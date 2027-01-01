package com.opsdeck.app.vpn

// Short calls for tests that change one or two settings. The app fills an XrayConfigRequest itself.
// The same file is in the tests of :app and of :core:vpn, because modules do not share their tests.

/** The configuration for the VPN with the server [vlessUri]. */
fun XrayConfigBuilder.buildXrayConfigJson(
    vlessUri: String,
    routingMode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
    adBlockEnabled: Boolean = true,
    useAdBlockDns: Boolean = true,
    customBlockedDomains: List<String> = emptyList(),
    filterListDomains: List<String> = emptyList(),
    includeGeositeAds: Boolean = false,
    includeDefaultDomains: Boolean = true,
    lowPowerMode: Boolean = true,
    enableTunInbound: Boolean = true,
    hasGeoData: Boolean = includeGeositeAds,
    tunMtu: Int = 1500,
    cdnAddressOverride: String = "",
    cdnPortOverride: Int = 0,
    localHttpProxyPort: Int = 10809,
    localHttpProxyUser: String = "",
    localHttpProxyPassword: String = "",
    localSshProxyUser: String = "",
    localSocksProxyPort: Int = 10808,
    hasGeoIpData: Boolean = hasGeoData,
    bypassGeoIpCountries: List<String> = emptyList(),
    customAllowedDomains: List<String> = emptyList(),
    sinkholeGeositeAds: Boolean = includeGeositeAds,
    geositeSinkholeRule: String = XrayConfigBuilder.GEOSITE_ADS_RULE,
    strictAdBlockDnsGuard: Boolean = false,
    blockedRegexPatterns: List<String> = emptyList(),
    allowLanProxy: Boolean = false,
    lanSocksPort: Int = 10808,
    lanHttpPort: Int = 10809,
    cnAllowedDomains: Set<String> = emptySet(),
    aiAllowedDomains: Set<String> = emptySet(),
    trafficRoutes: List<TrafficRouteRule> = emptyList(),
    restDirect: Boolean = false,
    restSites: List<String> = emptyList(),
    routeProbeUrl: String = XrayConfigBuilder.DEFAULT_ROUTE_PROBE_URL,
    blockedSitesLogPath: String? = null
): String = build(
    XrayConfigRequest(
        server = RouteServer(vlessUri, cdnAddressOverride, cdnPortOverride, isMain = true),
        adBlock = AdBlockInput(
            enabled = adBlockEnabled,
            useAdBlockDns = useAdBlockDns,
            customBlockedDomains = customBlockedDomains,
            customAllowedDomains = customAllowedDomains,
            allowedByKind = mapOf(TrafficKind.AI to aiAllowedDomains, TrafficKind.CHINA to cnAllowedDomains),
            filterListDomains = filterListDomains,
            blockedRegexPatterns = blockedRegexPatterns,
            includeDefaultDomains = includeDefaultDomains,
            includeGeositeAds = includeGeositeAds,
            geositeSinkholeRule = geositeSinkholeRule.takeIf { sinkholeGeositeAds },
            strictDnsGuard = strictAdBlockDnsGuard
        ),
        tunnel = TunnelInput(
            tunInbound = enableTunInbound,
            tunMtu = tunMtu,
            localSocksPort = localSocksProxyPort,
            localHttpPort = localHttpProxyPort,
            localUser = localHttpProxyUser,
            localPassword = localHttpProxyPassword,
            sshUser = localSshProxyUser,
            allowLanProxy = allowLanProxy,
            lanSocksPort = lanSocksPort,
            lanHttpPort = lanHttpPort
        ),
        routing = RoutingInput(
            mode = routingMode,
            bypassGeoIpCountries = bypassGeoIpCountries,
            hasGeoData = hasGeoData,
            hasGeoIpData = hasGeoIpData,
            trafficRoutes = trafficRoutes,
            restDirect = restDirect,
            restSites = restSites,
            routeProbeUrl = routeProbeUrl
        ),
        lowPowerMode = lowPowerMode,
        blockedSitesLogPath = blockedSitesLogPath
    )
)

/** The configuration for Ads only, where no server is used. */
fun XrayConfigBuilder.buildAdBlockOnlyConfigJson(
    useAdBlockDns: Boolean = true,
    customBlockedDomains: List<String> = emptyList(),
    filterListDomains: List<String> = emptyList(),
    includeGeositeAds: Boolean = false,
    includeDefaultDomains: Boolean = true,
    lowPowerMode: Boolean = true,
    tunMtu: Int = 1400,
    customAllowedDomains: List<String> = emptyList(),
    sinkholeGeositeAds: Boolean = includeGeositeAds,
    geositeSinkholeRule: String = XrayConfigBuilder.GEOSITE_ADS_RULE,
    strictAdBlockDnsGuard: Boolean = false,
    blockedRegexPatterns: List<String> = emptyList(),
    allowLanProxy: Boolean = false,
    lanSocksPort: Int = 10808,
    lanHttpPort: Int = 10809,
    blockedSitesLogPath: String? = null
): String = build(
    XrayConfigRequest(
        server = null,
        adBlock = AdBlockInput(
            useAdBlockDns = useAdBlockDns,
            customBlockedDomains = customBlockedDomains,
            customAllowedDomains = customAllowedDomains,
            filterListDomains = filterListDomains,
            blockedRegexPatterns = blockedRegexPatterns,
            includeDefaultDomains = includeDefaultDomains,
            includeGeositeAds = includeGeositeAds,
            geositeSinkholeRule = geositeSinkholeRule.takeIf { sinkholeGeositeAds },
            strictDnsGuard = strictAdBlockDnsGuard
        ),
        tunnel = TunnelInput(tunMtu = tunMtu, allowLanProxy = allowLanProxy, lanSocksPort = lanSocksPort, lanHttpPort = lanHttpPort),
        lowPowerMode = lowPowerMode,
        blockedSitesLogPath = blockedSitesLogPath
    )
)
