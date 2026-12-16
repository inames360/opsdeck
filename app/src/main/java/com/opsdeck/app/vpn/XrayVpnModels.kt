package com.opsdeck.app.vpn

import androidx.compose.runtime.Immutable
import com.google.gson.annotations.SerializedName

enum class PerAppProxyMode(val label: String, val subtitle: String) {
    ALL_APPS(
        label = "All Apps",
        subtitle = "Proxy every installed app (OpsDeck itself is bypassed to prevent SSH loops)"
    ),
    BYPASS_SELECTED(
        label = "Bypass Selected",
        subtitle = "Proxy all apps EXCEPT the ones you select below"
    ),
    ONLY_SELECTED(
        label = "Only Selected",
        subtitle = "Proxy ONLY the apps you select below (all other apps go direct)"
    )
}

enum class VpnServerSwitchRule(
    val shortLabel: String,
    val title: String,
    val subtitle: String
) {
    AUTO_BEST_MS(
        shortLabel = "Auto Best MS",
        title = "1 · Auto Best Real MS",
        subtitle = "Tests real end-to-end proxy latency on schedule and picks the fastest reachable server"
    ),
    COUNTRY_BEST(
        shortLabel = "Country Best",
        title = "2 · Country Best",
        subtitle = "Picks the fastest real-ms server inside your chosen country only"
    ),
    MANUAL_FAILOVER(
        shortLabel = "Manual + Failover",
        title = "3 · Manual + Auto Failover",
        subtitle = "Stays on your selected server; switches to the fastest backup only if unreachable"
    ),
    MANUAL_STRICT(
        shortLabel = "Manual Lock",
        title = "4 · Manual Strict Lock",
        subtitle = "Never auto-switches away from your selected server, even if it cannot connect"
    ),
    COUNTRY_FALLBACK_GLOBAL(
        shortLabel = "Country + Fallback",
        title = "5 · Country + Global Fallback",
        subtitle = "Prefers fastest server in your country; fails over globally if that country is down"
    ),
    SMART_STICKY(
        shortLabel = "Smart Sticky",
        title = "6 · Smart Sticky (Anti-Flap)",
        subtitle = "Stays on current server while healthy; only switches if another is ≥40 ms faster or current fails"
    );

    val usesCountry: Boolean
        get() = this == COUNTRY_BEST || this == COUNTRY_FALLBACK_GLOBAL

    val usesPeriodicCheck: Boolean
        get() = this != MANUAL_STRICT
}

enum class VpnAutoCheckInterval(val minutes: Int, val shortLabel: String, val label: String) {
    NEVER(-2, "Never", "Never auto-test real MS"),
    ON_DISCONNECT_ONLY(-1, "On Drop", "Only when VPN disconnects"),
    TEN_MIN(10, "10m", "Every 10 min"),
    THIRTY_MIN(30, "30m", "Every 30 min"),
    SIX_HOURS(360, "6h", "Every 6 hours");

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
        shortLabel = "TUN Mode",
        label = "TUN VPN (System-Wide)",
        subtitle = "Captures all selected apps' TCP, UDP & DNS traffic via Android VpnService"
    ),
    PROXY_ONLY(
        shortLabel = "Proxy Only",
        label = "Local Proxy (No TUN)",
        subtitle = "Runs SOCKS5 :10808 & HTTP :10809 without claiming VPN slot (coexists with Tailscale)"
    )
}

enum class VpnConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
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
data class VpnSettings(
    @SerializedName("profiles") val profiles: List<VpnProfile> = emptyList(),
    @SerializedName("activeProfileId") val activeProfileId: String? = null,
    @SerializedName("defaultRoutingMode") val defaultRoutingMode: VpnRoutingMode = VpnRoutingMode.GLOBAL_NO_ROUTING,
    @SerializedName("adBlockEnabled") val adBlockEnabled: Boolean = true,
    @SerializedName("adBlockOnlyMode") val adBlockOnlyMode: Boolean = false,
    @SerializedName("useAdBlockDns") val useAdBlockDns: Boolean = true,
    @SerializedName("enabledAdBlockListIds") val enabledAdBlockListIds: List<String> = AdBlockListManager.DEFAULT_ENABLED_LIST_IDS,
    @SerializedName("customAdBlockListUrls") val customAdBlockListUrls: List<String> = emptyList(),
    @SerializedName("adBlockLastUpdatedMs") val adBlockLastUpdatedMs: Long = 0L,
    @SerializedName("customBlockedDomains") val customBlockedDomains: List<String> = emptyList(),
    @SerializedName("perAppMode") val perAppMode: PerAppProxyMode = PerAppProxyMode.ALL_APPS,
    @SerializedName("selectedAppPackages") val selectedAppPackages: List<String> = emptyList(),
    /** Always-on low-power battery tuning: disables Xray logging/stats and uses lean socket timeouts. */
    @SerializedName("lowPowerBatteryMode") val lowPowerBatteryMode: Boolean = true,
    /** Live top-bar notification showing real-time Proxy vs Non-Proxy (Direct) speeds (pauses when screen is off). */
    @SerializedName("showLiveMetricsNotification") val showLiveMetricsNotification: Boolean = true,
    /** Automatically reconnect Xray VPN on device reboot when VPN permission is already granted. */
    @SerializedName("autoConnectOnBoot") val autoConnectOnBoot: Boolean = false,
    /** 6-rule proxy server switching policy. */
    @SerializedName("switchRule") val switchRule: VpnServerSwitchRule = VpnServerSwitchRule.MANUAL_FAILOVER,
    /** Preferred country code for Country Best / Country + Global Fallback rules (e.g. "DE"); blank = none chosen. */
    @SerializedName("preferredCountryCode") val preferredCountryCode: String = "",
    /** Auto real-ms check cadence in minutes: -2 (Never), -1 (On Drop), 10, 30, or 360. */
    @SerializedName("autoCheckIntervalMinutes") val autoCheckIntervalMinutes: Int = VpnAutoCheckInterval.THIRTY_MIN.minutes,
    /** Minimum real-ms improvement required before Smart Sticky switches away from a healthy server. */
    @SerializedName("hysteresisMarginMs") val hysteresisMarginMs: Int = 40,
    /** End-to-end HTTP 204 test URL dialed through the VPN outbound for real latency measurements. */
    @SerializedName("probeTestUrl") val probeTestUrl: String = VpnServerSwitchEngine.DEFAULT_PROBE_URL,
    /** Persisted JSON schema version for safe forward/backward migrations. */
    @SerializedName("tunnelMode") val tunnelMode: VpnTunnelMode = VpnTunnelMode.TUN_VPN,
    @SerializedName("tunMtu") val tunMtu: Int = 1400,
    @SerializedName("schemaVersion") val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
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
    val sessionId: Long = 0L
)

/**
 * Per-App Proxy preset for AI assistants, AI agents, coding agents, and generative AI apps that are often
 * geo-restricted. Routing only these apps through Xray-core keeps every other app direct.
 */
val AI_ONLY_SELECTED_PRESET_PACKAGES: List<String> = listOf(
    // Frontier AI Assistants
    "com.openai.chatgpt",                             // ChatGPT (OpenAI)
    "com.anthropic.claude",                           // Claude (Anthropic)
    "com.google.android.apps.bard",                   // Google Gemini
    "com.google.android.apps.labs.language.tailwind", // NotebookLM / Gemini Notebook
    "ai.x.grok",                                      // Grok (xAI)
    "ai.perplexity.app.android",                      // Perplexity
    "ai.perplexity.comet",                            // Perplexity Comet
    "com.microsoft.copilot",                          // Microsoft Copilot
    "com.microsoft.office.officehubrow",              // Microsoft 365 Copilot
    "ai.mistral.chat",                                // Mistral Vibe / Le Chat
    "com.facebook.stella",                            // Meta AI
    // AI Agents & Coding
    "tech.butterfly.app",                             // Manus AI Agent
    "com.poe.android",                                // Poe (Multi-model AI)
    "com.replit.app",                                 // Replit AI Agent
    "com.github.android",                             // GitHub (Copilot mobile)
    "ai.character.app",                               // Character.AI
    // Generative Voice & Music AI
    "io.elevenlabs.coreapp",                          // ElevenLabs
    "com.suno.android",                               // Suno AI
    // OAuth & Play Integrity runtime (needed for app sign-in when Google services are blocked)
    "com.google.android.gms"
)

/**
 * Filters a Per-App VPN [preset] to packages actually installed on the device when [installedPackages]
 * is already loaded; returns the full [preset] if the installed list is not yet loaded.
 */
fun resolveInstalledPresetPackages(preset: List<String>, installedPackages: Set<String>): List<String> =
    if (installedPackages.isEmpty()) preset else preset.filter { it in installedPackages }

/**
 * Broader "Only Selected" Per-App Proxy preset for networks that block common global services: the AI preset plus
 * messaging, Google core apps, mainstream browsers and Microsoft cloud apps. Everything else stays direct.
 */
val GFW_ONLY_SELECTED_PRESET_PACKAGES: List<String> = (AI_ONLY_SELECTED_PRESET_PACKAGES + listOf(
    // Messaging & Social
    "com.whatsapp",
    "org.telegram.messenger",
    "com.linkedin.android",
    // Google Core & Apps
    "com.android.vending",
    "com.google.android.gms",
    "com.google.android.gsf",
    "com.google.android.gm",
    "com.google.android.youtube",
    "com.google.android.apps.maps",
    "com.google.android.apps.photos",
    "com.google.android.keep",
    "com.google.android.googlequicksearchbox",
    "com.google.android.apps.walletnfcrel",
    "com.google.android.apps.authenticator2",
    // Browsers
    "com.android.chrome",
    "org.mozilla.firefox",
    // Microsoft Cloud
    "com.microsoft.skydrive",
    "com.microsoft.office.outlook",
    "com.microsoft.office.officehubrow",
    "com.azure.authenticator"
)).distinct()

/** Built-in fleet VPN profiles = the ones bundled in this build's optional seed (empty in the public build). */
val DEFAULT_FLEET_VPN_PROFILES: List<VpnProfile>
    get() = com.opsdeck.app.config.BuiltInSeed.vpnProfiles()
