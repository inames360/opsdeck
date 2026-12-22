package com.opsdeck.app.vpn

/**
 * The one routing decision for [OpsDeckVpnService]. There is a single Android `VpnService` (Android allows one
 * active VPN per user), and every start, from any entry point, goes through this router:
 *
 * ```
 * Traffic (apps)
 *   ↓  App scope ........ which apps enter tun0 at all (Per-App rules + presets)      -> VpnTunBuilder
 *   ↓  Router ........... picks exactly one mode per connection                       -> TunnelRouter
 *       ├─ VPN Only ....... VPN engine on,  AdBlock engine off
 *       ├─ AdBlock Only ... VPN engine off, AdBlock engine on, direct egress
 *       └─ VPN + AdBlock .. both engines in the same Xray instance
 *   ↓  Packet routing ... LAN/CN bypass rules, TUN vs local proxy                    -> XrayConfigBuilder routing
 *   ↓  Engines .......... VPN = proxy outbound, AdBlock = DNS sinkhole + block rules  -> XrayConfigBuilder
 * ```
 *
 * Mode isolation rules enforced here:
 * - Block Ad Only is its own saved mode (`adBlockOnlyMode`); it never changes `adBlockEnabled`, which only
 *   decides VPN Only vs VPN + AdBlock.
 * - A start that names no profile (Always-on VPN, system restart, boot) restores the saved mode.
 * - Only an explicit profile start leaves Block Ad Only; that is the user choosing a VPN server.
 */
enum class TunnelTrafficMode(val label: String) {
    VPN_ONLY("VPN Only"),
    ADBLOCK_ONLY("AdBlock Only"),
    VPN_ADBLOCK("VPN + AdBlock")
}

/** VPN engine input: the proxy profile whose outbound carries traffic. */
data class VpnEnginePlan(val profile: VpnProfile)

/** AdBlock engine input: DNS sinkhole servers and extra blocked domains. */
data class AdBlockEnginePlan(val useAdBlockDns: Boolean, val customBlockedDomains: List<String>)

/** Packet routing input: bypass rules and whether a TUN interface carries the traffic. */
data class PacketRoutingPlan(val routingMode: VpnRoutingMode, val transport: VpnTunnelMode) {
    val isProxyOnly: Boolean get() = transport == VpnTunnelMode.PROXY_ONLY
}

/** App inclusion/exclusion input for the TUN builder. */
data class AppScopePlan(val mode: PerAppProxyMode, val packages: List<String>) {
    val summary: String
        get() = when (mode) {
            PerAppProxyMode.ALL_APPS -> "All Apps"
            PerAppProxyMode.BYPASS_SELECTED -> "Bypass ${packages.size} app(s)"
            PerAppProxyMode.ONLY_SELECTED -> "Only ${packages.size} app(s)"
        }
}

/** Everything one connection needs, split by engine. Built once per start and never mutated. */
data class TunnelPlan(
    val mode: TunnelTrafficMode,
    val vpn: VpnEnginePlan?,
    val adBlock: AdBlockEnginePlan?,
    val routing: PacketRoutingPlan,
    val apps: AppScopePlan
) {
    val adBlockOn: Boolean get() = adBlock != null
    val isAdBlockOnly: Boolean get() = mode == TunnelTrafficMode.ADBLOCK_ONLY
    val scopeSummary: String get() = if (routing.isProxyOnly) "Local Proxy" else apps.summary
}

/** What an entry point (Home card, tile, widget, boot, consent activity) should ask the service to start. */
data class TunnelStartRequest(val profileId: String?, val honorSwitchRule: Boolean, val needsTun: Boolean) {
    val isAdBlockOnly: Boolean get() = profileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
}

object TunnelRouter {

    /** The mode the saved settings will start in, for status surfaces. */
    fun savedMode(settings: VpnSettings): TunnelTrafficMode = when {
        settings.adBlockOnlyMode -> TunnelTrafficMode.ADBLOCK_ONLY
        settings.effectiveAdBlock(settings.activeProfile) -> TunnelTrafficMode.VPN_ADBLOCK
        else -> TunnelTrafficMode.VPN_ONLY
    }

    /**
     * True when a start must run Block Ad Only: explicitly requested, or a start that names no profile
     * (Always-on VPN / system restart via `SERVICE_INTERFACE`) while Block Ad Only is the saved mode.
     */
    fun isAdBlockOnlyStart(requestedProfileId: String?, adBlockOnlyMode: Boolean): Boolean =
        requestedProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY ||
            (requestedProfileId == null && adBlockOnlyMode)

    /** Block Ad Only always needs a TUN; VPN modes need one unless the user chose local proxy only. Unknown settings: assume TUN. */
    fun needsTun(settings: VpnSettings?): Boolean =
        settings == null || settings.adBlockOnlyMode || settings.tunnelMode != VpnTunnelMode.PROXY_ONLY

    /**
     * True when [settings] has a playable start target without opening VPN Config first:
     * Block Ad Only, a synced active profile, or a synced backup allowed by a non-strict switch rule.
     */
    fun hasReadyStartTarget(settings: VpnSettings): Boolean {
        if (settings.adBlockOnlyMode) return true
        val active = settings.activeProfile ?: return false
        if (XrayConfigBuilder.parseProxyUri(active.vlessUri) != null) return true
        return settings.switchRule != VpnServerSwitchRule.MANUAL_STRICT &&
            settings.profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) }
    }

    /** The start request every entry point uses, so they all restore the same saved mode. */
    fun startRequest(settings: VpnSettings): TunnelStartRequest =
        if (settings.adBlockOnlyMode) {
            TunnelStartRequest(OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, honorSwitchRule = false, needsTun = true)
        } else {
            TunnelStartRequest(settings.activeProfile?.id, honorSwitchRule = true, needsTun = needsTun(settings))
        }

    /** Resolves the per-connection plan. [profile] is the resolved VPN profile (a placeholder in Block Ad Only). */
    fun plan(settings: VpnSettings, profile: VpnProfile, isAdBlockOnly: Boolean): TunnelPlan {
        val apps = AppScopePlan(settings.perAppMode, settings.selectedAppPackages)
        val adBlockPlan = AdBlockEnginePlan(settings.useAdBlockDns, settings.customBlockedDomains)
        if (isAdBlockOnly) {
            val adBlockApps = if (settings.effectiveAdBlockOnlyAllApps) {
                AppScopePlan(PerAppProxyMode.ALL_APPS, emptyList())
            } else {
                apps
            }
            return TunnelPlan(
                mode = TunnelTrafficMode.ADBLOCK_ONLY,
                vpn = null,
                adBlock = adBlockPlan,
                // Direct egress: LAN/private always bypasses, and filtering needs a TUN to see DNS and SNI.
                routing = PacketRoutingPlan(VpnRoutingMode.BYPASS_LAN_AND_PRIVATE, VpnTunnelMode.TUN_VPN),
                apps = adBlockApps
            )
        }
        val adBlockOn = settings.effectiveAdBlock(profile)
        return TunnelPlan(
            mode = if (adBlockOn) TunnelTrafficMode.VPN_ADBLOCK else TunnelTrafficMode.VPN_ONLY,
            vpn = VpnEnginePlan(profile),
            adBlock = if (adBlockOn) adBlockPlan else null,
            routing = PacketRoutingPlan(settings.effectiveRoutingMode(profile), settings.tunnelMode),
            apps = apps
        )
    }
}
