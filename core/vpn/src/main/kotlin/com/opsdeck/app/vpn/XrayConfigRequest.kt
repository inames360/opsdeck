package com.opsdeck.app.vpn

/** Everything one Xray configuration is made from. The VPN and Ads only use the same one, see [XrayConfigBuilder.build]. */
data class XrayConfigRequest(
    /** The server that carries the traffic. Null for Ads only: everything goes direct, and [routing] is not used. */
    val server: RouteServer?,
    val adBlock: AdBlockInput = AdBlockInput(),
    val tunnel: TunnelInput = TunnelInput(),
    val routing: RoutingInput = RoutingInput(),
    /**
     * Servers that can take over from [server] while the core runs. They only count when the app can reach the core, so
     * [TunnelInput.localUser] has to be set. With none the configuration is the one for a single server.
     */
    val standby: List<RouteServer> = emptyList(),
    val lowPowerMode: Boolean = true,
    /** The core writes the refused connections here, or nowhere. */
    val blockedSitesLogPath: String? = null
)

/** What is blocked, and what is allowed in spite of that. */
data class AdBlockInput(
    val enabled: Boolean = true,
    val useAdBlockDns: Boolean = true,
    val customBlockedDomains: List<String> = emptyList(),
    val customAllowedDomains: List<String> = emptyList(),
    /**
     * Allowed domains that the site database has under a kind of traffic. They keep the way out of that kind, and those
     * of China its resolver.
     */
    val allowedByKind: Map<TrafficKind, Set<String>> = emptyMap(),
    val filterListDomains: List<String> = emptyList(),
    val blockedRegexPatterns: List<String> = emptyList(),
    val includeDefaultDomains: Boolean = true,
    val includeGeositeAds: Boolean = false,
    /** Which geosite rule DNS uses, or null for none; the app passes its own file without the allowed domains. */
    val geositeSinkholeRule: String? = if (includeGeositeAds) XrayConfigBuilder.GEOSITE_ADS_RULE else null,
    val strictDnsGuard: Boolean = false
)

/** Where traffic comes in: the tunnel, the proxies of this phone, and those for other devices. */
data class TunnelInput(
    /** Off for "Proxy only". Ads only always needs it. */
    val tunInbound: Boolean = true,
    val tunMtu: Int = 1500,
    val localSocksPort: Int = 10808,
    val localHttpPort: Int = 10809,
    val localUser: String = "",
    val localPassword: String = "",
    /** Login the app uses for its SSH connections; they take the VPN server even where a country goes direct. */
    val sshUser: String = "",
    val allowLanProxy: Boolean = false,
    val lanSocksPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_SOCKS_PORT,
    val lanHttpPort: Int = XrayAdBlockConfigSupport.DEFAULT_LAN_HTTP_PORT
)

/** Which traffic does not use the server. */
data class RoutingInput(
    val mode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
    val bypassGeoIpCountries: List<String> = emptyList(),
    val hasGeoData: Boolean = false,
    val hasGeoIpData: Boolean = hasGeoData,
    /** Traffic that takes another way out than the server. */
    val trafficRoutes: List<TrafficRouteRule> = emptyList(),
    /** Traffic without a route of its own goes direct instead of to the server. */
    val restDirect: Boolean = false,
    /** Sites the user sends with everything else, whatever list or country they belong to. */
    val restSites: List<String> = emptyList(),
    val routeProbeUrl: String = XrayConfigBuilder.DEFAULT_ROUTE_PROBE_URL
)
