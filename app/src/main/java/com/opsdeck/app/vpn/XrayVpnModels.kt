package com.opsdeck.app.vpn

import androidx.compose.runtime.Immutable
import com.google.gson.annotations.SerializedName

/** Stored server rules. The screen shows them as a [VpnServerChooser] with one switch. */
enum class VpnServerSwitchRule {
    /** Always the fastest reachable server. */
    AUTO_BEST_MS,

    /** The fastest server inside the chosen country only. */
    COUNTRY_BEST,

    /** Stays on the user's server and moves to a backup only while it cannot be reached. */
    MANUAL_FAILOVER,

    /** Never leaves the user's server, even if it cannot connect. */
    MANUAL_STRICT,

    /** Prefers the chosen country and uses other countries while all its servers are down. */
    COUNTRY_FALLBACK_GLOBAL,

    /** Like [AUTO_BEST_MS], but only moves for a clear gain or when the current server fails. */
    SMART_STICKY;

    val usesCountry: Boolean
        get() = this == COUNTRY_BEST || this == COUNTRY_FALLBACK_GLOBAL

    val usesPeriodicCheck: Boolean
        get() = this != MANUAL_STRICT
}

enum class VpnAutoCheckInterval(val minutes: Int, val shortLabel: String, val label: String) {
    NEVER(-2, "Never", "Never test automatically"),
    ON_DISCONNECT_ONLY(-1, "On drop", "Only when VPN disconnects"),
    TEN_MIN(10, "10 min", "Every 10 min"),
    THIRTY_MIN(30, "30 min", "Every 30 min"),
    SIX_HOURS(360, "6 hours", "Every 6 hours");

    val isNever: Boolean get() = this == NEVER
    val isOnDisconnectOnly: Boolean get() = this == ON_DISCONNECT_ONLY
    val isPeriodic: Boolean get() = minutes > 0

    companion object {
        /** Maps persisted minutes (-2 = Never, -1 = On Drop, 10/30/360 = periodic; legacy 0 -> 30m). */
        fun fromMinutes(minutes: Int): VpnAutoCheckInterval =
            entries.find { it.minutes == minutes } ?: THIRTY_MIN
    }
}

enum class VpnTunnelMode(val shortLabel: String, val label: String, val subtitle: String) {
    TUN_VPN(
        shortLabel = "Whole phone",
        label = "TUN VPN (System-Wide)",
        subtitle = "All chosen apps use the VPN (TUN)"
    ),
    PROXY_ONLY(
        shortLabel = "Local proxy",
        label = "Local Proxy (No TUN)",
        subtitle = "Only apps you point to SOCKS5 :10808 or HTTP :10809. Works next to another VPN such as Tailscale"
    )
}

enum class VpnConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

/** What a [VpnConnectionState] alone does not say. */
enum class VpnPhase {
    USUAL,

    /** CONNECTING, but nothing happens until the next try. */
    WAITING,

    /** The user turned the VPN off, and the connection is about to end. */
    STOPPING
}

/**
 * End-to-end traffic health of a CONNECTED tunnel, verified through the live Xray core.
 * Written only by [OpsDeckVpnService]; CONNECTED alone does not mean traffic flows.
 */
enum class VpnHealth {
    UNKNOWN,
    VERIFYING,
    OK,
    DEGRADED
}

@Immutable
data class VpnProfile(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("vlessUri") val vlessUri: String,
    @SerializedName("nodeHostname") val nodeHostname: String = "",
    /** Null inherits the global default routing mode; non-null overrides routing for this proxy. */
    @SerializedName("routingModeOverride") val routingModeOverride: VpnRoutingMode? = null,
    /** Null inherits the global AdBlock toggle; non-null overrides AdBlock for this proxy. */
    @SerializedName("adBlockOverride") val adBlockOverride: Boolean? = null,
    /** ISO-like country tag (e.g. "DE", "GB"). Blank falls back to a flag emoji in the profile name. */
    @SerializedName("countryCode") val countryCode: String = "",
    /** Last real end-to-end proxy delay in ms: >0 = reachable ms, -2 = unreachable/timeout, -1 = untested. */
    @SerializedName("lastRealDelayMs") val lastRealDelayMs: Long = -1L,
    /** Epoch ms when [lastRealDelayMs] was last measured. */
    @SerializedName("lastDelayCheckedAtMs") val lastDelayCheckedAtMs: Long = 0L,
    /** Optional Cloudflare CDN Clean-IP / edge host override (keeps original SNI & Host header intact). */
    @SerializedName("cdnAddressOverride") val cdnAddressOverride: String = "",
    /** Optional Cloudflare HTTPS port override (0 = use URI port; e.g. 443, 2053, 2083, 2087, 2096, 8443). */
    @SerializedName("cdnPortOverride") val cdnPortOverride: Int = 0
) {
    /**
     * Compact badge label when a Cloudflare CDN Clean-IP or HTTPS port override is configured,
     * e.g. `"CF: 104.16.132.229:443"` or `"CF: :2053"`, or `null` when no override is active.
     */
    fun cfOverrideBadgeLabel(defaultPort: Int = 443): String? {
        val cleanAddr = cdnAddressOverride.trim()
        val hasAddr = cleanAddr.isNotEmpty()
        val hasPort = cdnPortOverride in 1..65535
        if (!hasAddr && !hasPort) return null
        val effectivePort = if (hasPort) cdnPortOverride else defaultPort.coerceIn(1, 65535)
        return if (hasAddr) "CF: $cleanAddr:$effectivePort" else "CF: :$effectivePort"
    }
}

@Immutable
data class CustomPerAppPreset(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("mode") val mode: PerAppProxyMode = PerAppProxyMode.ONLY_SELECTED,
    @SerializedName("packages") val packages: List<String> = emptyList()
)

@Immutable
data class VpnSettings(
    @SerializedName("profiles") val profiles: List<VpnProfile> = emptyList(),
    @SerializedName("activeProfileId") val activeProfileId: String? = null,
    @SerializedName("defaultRoutingMode") val defaultRoutingMode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
    @SerializedName("bypassGeoIpCountries") val bypassGeoIpCountries: List<String> = emptyList(),
    @SerializedName("adBlockEnabled") val adBlockEnabled: Boolean = true,
    @SerializedName("adBlockOnlyMode") val adBlockOnlyMode: Boolean = false,
    @SerializedName("adBlockOnlyAllApps") val adBlockOnlyAllApps: Boolean? = true,
    @SerializedName("geositeAdsEnabled") val geositeAdsEnabled: Boolean? = true,
    @SerializedName("strictAdBlockDnsGuard") val strictAdBlockDnsGuard: Boolean = false,
    @SerializedName("adBlockAutoApplyRefresh") val adBlockAutoApplyRefresh: Boolean = false,
    @SerializedName("useAdBlockDns") val useAdBlockDns: Boolean = true,
    @SerializedName("enabledAdBlockListIds") val enabledAdBlockListIds: List<String> = AdBlockListManager.DEFAULT_ENABLED_LIST_IDS,
    @SerializedName("customAdBlockListUrls") val customAdBlockListUrls: List<String> = emptyList(),
    @SerializedName("adBlockLastUpdatedMs") val adBlockLastUpdatedMs: Long = 0L,
    @SerializedName("customBlockedDomains") val customBlockedDomains: List<String> = emptyList(),
    @SerializedName("customAllowedDomains") val customAllowedDomains: List<String> = emptyList(),
    /** Off by default: exempts the JPush / Getui push hosts that ad lists block. */
    @SerializedName("keepPushServices") val keepPushServices: Boolean = false,
    @SerializedName("perAppMode") val perAppMode: PerAppProxyMode = PerAppProxyMode.ALL_APPS,
    @SerializedName("selectedAppPackages") val selectedAppPackages: List<String> = emptyList(),
    /** The chosen apps of each mode while the other one is in use, see [withPerAppMode]; null = never kept. */
    @SerializedName("onlyModeApps") val onlyModeApps: List<String>? = null,
    @SerializedName("bypassModeApps") val bypassModeApps: List<String>? = null,
    @SerializedName("customPerAppPresets") val customPerAppPresets: List<CustomPerAppPreset> = emptyList(),
    /** AI, Hong Kong and China each with their own way out while all apps stay in the VPN and its ad blocking. */
    @SerializedName("trafficRoutesEnabled") val trafficRoutesEnabled: Boolean = false,
    /** Null = never set up, so turning it on suggests the usual ones. */
    @SerializedName("trafficRoutes") val trafficRoutes: List<TrafficRoute>? = null,
    /** Sites that the user sends with everything else although a list or their address says otherwise; the other own sites are in [trafficRoutes]. */
    @SerializedName("restSites") val restSites: List<String> = emptyList(),
    /** With the routes on: all other traffic goes direct, and only the kinds above use a server. */
    @SerializedName("restDirect") val restDirect: Boolean = false,
    /** A kind of traffic never leaves from another country than the chosen one, even when no server there works. */
    @SerializedName("onlyChosenCountries") val onlyChosenCountries: Boolean = false,
    /** Where the user is; null = never chosen. */
    @SerializedName("place") val place: VpnPlace? = null,
    /** The user's changed routes of the other places. */
    @SerializedName("placeRoutes") val placeRoutes: List<PlaceRoutes>? = null,
    /** The user was offered this place and stays with [place]. */
    @SerializedName("placeKept") val placeKept: VpnPlace? = null,
    /** Shorter idle-connection timeouts, fewer server tests and traffic samples, and host sync at most every 60 minutes. */
    @SerializedName("lowPowerBatteryMode") val lowPowerBatteryMode: Boolean = true,
    /** Live top-bar notification showing real-time Proxy vs Non-Proxy (Direct) speeds (pauses when screen is off). */
    @SerializedName("showLiveMetricsNotification") val showLiveMetricsNotification: Boolean = true,
    /** Automatically reconnect Xray VPN on device reboot when VPN permission is already granted. */
    @SerializedName("autoConnectOnBoot") val autoConnectOnBoot: Boolean = false,
    /** 6-rule proxy server switching policy. */
    @SerializedName("switchRule") val switchRule: VpnServerSwitchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
    /** Names of the [VpnServerChooser] choices whose switch the user turned off, so coming back to one keeps it off. */
    @SerializedName("chooserSwitchesOff") val chooserSwitchesOff: List<String>? = null,
    /** Preferred country code for Country Best / Country + Global Fallback rules (e.g. "DE"); blank = none chosen. */
    @SerializedName("preferredCountryCode") val preferredCountryCode: String = "",
    /** Off by default: automatic switching never picks a server tagged Hong Kong or China, where many AI services refuse access. */
    @SerializedName("autoSwitchSkipHkCn") val autoSwitchSkipHkCn: Boolean = false,
    /** Auto real-ms check cadence in minutes: -2 (Never), -1 (On Drop), 10, 30, or 360. */
    @SerializedName("autoCheckIntervalMinutes") val autoCheckIntervalMinutes: Int = VpnAutoCheckInterval.THIRTY_MIN.minutes,
    /** Minimum real-ms improvement required before Smart Sticky switches away from a healthy server. */
    @SerializedName("hysteresisMarginMs") val hysteresisMarginMs: Int = 40,
    /** End-to-end HTTP 204 test URL dialed through the VPN outbound for real latency measurements. */
    @SerializedName("probeTestUrl") val probeTestUrl: String = VpnServerSwitchEngine.DEFAULT_PROBE_URL,
    /** Persisted JSON schema version for safe forward/backward migrations. */
    @SerializedName("tunnelMode") val tunnelMode: VpnTunnelMode = VpnTunnelMode.TUN_VPN,
    @SerializedName("tunMtu") val tunMtu: Int = 1400,
    @SerializedName("allowLanProxy") val allowLanProxy: Boolean = false,
    @SerializedName("schemaVersion") val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    companion object {
        /** 3: the automatic routes of a place changed, see [withPresentUsualRoutes]. */
        const val CURRENT_SCHEMA_VERSION = 3
        internal const val SCHEMA_PRESENT_ROUTES = 3
    }
    /** Makes this server the active one. That always means VPN, so it leaves Ads only. */
    fun withChosenServer(profileId: String): VpnSettings = copy(activeProfileId = profileId, adBlockOnlyMode = false)

    val activeProfile: VpnProfile?
        get() = profiles.find { it.id == activeProfileId } ?: profiles.firstOrNull()

    fun effectiveRoutingMode(profile: VpnProfile?): VpnRoutingMode =
        profile?.routingModeOverride ?: defaultRoutingMode

    fun effectiveAdBlock(profile: VpnProfile?): Boolean =
        profile?.adBlockOverride ?: adBlockEnabled

    /**
     * Filter lists are needed when AdBlock is on for the VPN or Block Ad Only is the saved mode.
     * Block Ad Only must not flip [adBlockEnabled] (that switch controls AdBlock inside the VPN).
     * A profile whose AdBlock override is On also needs them, even with the global switch off.
     */
    fun usesAdBlockLists(): Boolean = adBlockEnabled || adBlockOnlyMode || profiles.any { it.adBlockOverride == true }

    /** Default-on: Block Ad Only filters every app without mutating the VPN's Per-App Proxy selection. */
    val effectiveAdBlockOnlyAllApps: Boolean get() = adBlockOnlyAllApps ?: true

    /** The user's allowlist, the e-mail link hosts the user did not block, and the push hosts when [keepPushServices] is on. */
    val effectiveAllowedDomains: List<String>
        get() = customAllowedDomains + keptEmailLinkDomains + keptPushDomains

    /** A push host that the user blocks stays blocked. */
    val keptPushDomains: List<String>
        get() = if (keepPushServices) AdBlockListSafety.PUSH_SERVICE_DOMAINS - customBlockedDomains.toSet() else emptyList()

    val keptEmailLinkDomains: List<String> get() = AdBlockListSafety.KEPT_DOMAINS.filterNot { host ->
        customBlockedDomains.any { it == host || it.endsWith(".$host") || host.endsWith(".$it") }
    }

    /** Default-on: bundled `geosite:category-ads-all` database; nullable for safe legacy Gson decode. */
    val effectiveGeositeAdsEnabled: Boolean get() = geositeAdsEnabled ?: true
}

@Immutable
data class VpnRuntimeSnapshot(
    val state: VpnConnectionState = VpnConnectionState.DISCONNECTED,
    val activeProfileName: String = "",
    val activeProfileId: String? = null,
    val routingMode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
    val adBlockEnabled: Boolean = false,
    val adBlockDomainCount: Int = 0,
    val lowPowerBatteryMode: Boolean = true,
    val perAppSummary: String = "All Apps",
    val statusMessage: String = "Disconnected",
    val connectedSinceMs: Long = 0L,
    val coreVersion: String = "",
    val lastDelayMs: Long = -1L,
    val proxyRxBytesPerSec: Long = 0L,
    val proxyTxBytesPerSec: Long = 0L,
    val directRxBytesPerSec: Long = 0L,
    val directTxBytesPerSec: Long = 0L,
    val proxyTotalRxBytes: Long = 0L,
    val proxyTotalTxBytes: Long = 0L,
    val directTotalRxBytes: Long = 0L,
    val directTotalTxBytes: Long = 0L,
    val switchRule: VpnServerSwitchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
    val lastSwitchReason: String = "",
    val lastAutoCheckMs: Long = 0L,
    /** Verified end-to-end traffic health (only meaningful while [state] is CONNECTED). */
    val health: VpnHealth = VpnHealth.UNKNOWN,
    /** Monotonic id of the tunnel session this snapshot belongs to (incremented per successful start). */
    val sessionId: Long = 0L,
    /** Active LAN/Hotspot proxy ports when `allowLanProxy` is enabled; 0 when loopback-only. */
    val lanSocksPort: Int = 0,
    val lanHttpPort: Int = 0,
    /** Countries of "Different routes" that no server reaches now. */
    val routesDown: List<String> = emptyList(),
    /** Kinds of traffic that take another way for now, because the chosen country does not answer. */
    val standIns: List<RouteStandIn> = emptyList(),
    /** The only kinds of traffic this tunnel sends through a server, because all other traffic goes direct; null = all of it. */
    val vpnOnlyFor: List<TrafficKind>? = null,
    /** All other traffic goes direct and nothing is set to use the main server, so [health] is about the phone's own connection. */
    val isMainServerIdle: Boolean = false,
    val phase: VpnPhase = VpnPhase.USUAL,
    /** Speed and data of each route; empty where nothing has a route of its own. */
    val routeTraffic: List<RouteTraffic> = emptyList()
) {
    /** The same status with all speeds and amounts at 0. */
    fun withoutTraffic(): VpnRuntimeSnapshot = copy(
        proxyRxBytesPerSec = 0L, proxyTxBytesPerSec = 0L, directRxBytesPerSec = 0L, directTxBytesPerSec = 0L,
        proxyTotalRxBytes = 0L, proxyTotalTxBytes = 0L, directTotalRxBytes = 0L, directTotalTxBytes = 0L,
        routeTraffic = emptyList()
    )
}

/** [kind] leaves by [via] for now: a country, [TrafficRoute.DIRECT] or [TrafficRoute.MAIN_SERVER]. */
@Immutable
data class RouteStandIn(val kind: TrafficKind, val country: String, val via: String)

/** Built-in fleet VPN profiles = the ones bundled in this build's optional seed (empty in the public build). */
val DEFAULT_FLEET_VPN_PROFILES: List<VpnProfile>
    get() = com.opsdeck.app.config.BuiltInSeed.vpnProfiles()
