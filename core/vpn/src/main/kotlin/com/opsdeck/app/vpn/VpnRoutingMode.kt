package com.opsdeck.app.vpn

/** How the tunnel splits traffic. Stored by constant name, so the names must not change. */
enum class VpnRoutingMode(val label: String, val subtitle: String) {
    GLOBAL_NO_ROUTING(
        label = "No Routing (Direct Proxy)",
        subtitle = "Send all traffic straight through the proxy without split-routing rules"
    ),
    BYPASS_LAN_AND_PRIVATE(
        label = "Bypass LAN & Tailscale",
        subtitle = "Direct + Android 13+ kernel TUN bypass for LAN/NAS (192.168/16, 10/8, 172.16/12) & Tailscale (100.64/10)"
    ),
    BYPASS_LAN_AND_CN(
        label = "Bypass LAN & China",
        subtitle = "Direct access for LAN, Tailscale, and China (geoip:cn / geosite:cn) + UDP 443 QUIC block"
    ),
    BYPASS_LAN_CN_HK(
        label = "Bypass LAN, CN & HK",
        subtitle = "Direct access for LAN, Tailscale, China (geoip:cn / geosite:cn) & Hong Kong (geoip:hk / .hk); Google & AI stay proxied"
    );

    val shortLabel: String
        get() = when (this) {
            GLOBAL_NO_ROUTING -> "No Route"
            BYPASS_LAN_AND_PRIVATE -> "Split LAN"
            BYPASS_LAN_AND_CN -> "LAN + CN"
            BYPASS_LAN_CN_HK -> "LAN+CN+HK"
        }

    val bypassesLan: Boolean
        get() = this != GLOBAL_NO_ROUTING

    val builtInGeoIpCountries: List<String>
        get() = when (this) {
            BYPASS_LAN_AND_CN -> listOf("CN")
            BYPASS_LAN_CN_HK -> listOf("CN", "HK")
            else -> emptyList()
        }
}
