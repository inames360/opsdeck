package com.opsdeck.app.vpn

/** How the tunnel splits traffic. Stored by constant name, so the names must not change. */
enum class VpnRoutingMode(val label: String) {
    GLOBAL_NO_ROUTING("All via proxy"),
    BYPASS_LAN_AND_PRIVATE("Bypass LAN & Tailscale"),
    BYPASS_LAN_AND_CN("Bypass LAN & China"),
    BYPASS_LAN_CN_HK("Bypass LAN, CN & HK");

    val shortLabel: String
        get() = when (this) {
            GLOBAL_NO_ROUTING -> "All via proxy"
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
