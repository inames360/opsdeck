package com.opsdeck.app.vpn

import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import com.opsdeck.app.model.SafeLog
import java.net.InetAddress

/**
 * Extracted Android [VpnService.Builder] configuration, kernel-level LAN/NAS route bypass (API 33+),
 * and Per-App Proxy rule applicator for [OpsDeckVpnService].
 */
internal object VpnTunBuilder {

    private const val TAG = "VpnTunBuilder"

    /** Local LAN (RFC1918), Tailscale CGNAT, and IPv4/IPv6 link-local/ULA prefixes excluded from TUN when LAN bypass is enabled. */
    internal val LOCAL_BYPASS_CIDRS: List<Pair<String, Int>> = listOf(
        "10.0.0.0" to 8,
        "172.16.0.0" to 12,
        "192.168.0.0" to 16,
        "100.64.0.0" to 10,
        "169.254.0.0" to 16,
        "fc00::" to 7,
        "fe80::" to 10
    )

    internal fun shouldExcludeLocalLanRoutes(routingMode: VpnRoutingMode): Boolean =
        routingMode.bypassesLan

    fun configureTunBuilder(
        builder: VpnService.Builder,
        packageName: String,
        profileName: String,
        settings: VpnSettings,
        adBlockOn: Boolean,
        effectiveRoutingMode: VpnRoutingMode = settings.defaultRoutingMode,
        appScope: AppScopePlan = AppScopePlan(settings.perAppMode, settings.selectedAppPackages)
    ) {
        val safeMtu = settings.tunMtu.coerceIn(1280, 1500)
        builder
            .setSession("OpsDeck · $profileName")
            .setMtu(safeMtu)
            // 172.19.0.1/30 instead of 10.0.0.2/30: home routers often sit on 10.0.0.1, which would land in the TUN.
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
        // No IPv6 address and no route: Android then refuses IPv6 at once ("unreachable") and nothing passes the VPN by.
        // Xray answers names with IPv4 only and accepts a connection before it reaches the other side. An app that knows
        // IPv6 addresses of its own, such as WeChat for pictures, got "connected" on a line without IPv6 and never fell
        // back to IPv4. Never call allowFamily(AF_INET6) here: IPv6 would leave outside the VPN.

        // Xray answers these itself (port 53 -> dns-out): sinkhole first, then the resolver
        XrayConfigBuilder.tunDnsServers(adBlockOn, settings.useAdBlockDns).forEach { builder.addDnsServer(it) }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // On Android 13+ (API 33+), exclude RFC1918 & Tailscale prefixes at the kernel TUN layer so local NAS/LAN
        // traffic bypasses tun0 completely with native latency and local discovery support.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shouldExcludeLocalLanRoutes(effectiveRoutingMode)) {
            LOCAL_BYPASS_CIDRS.forEach { (addr, prefixLen) ->
                runCatching {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(addr), prefixLen))
                }.onFailure { err ->
                    SafeLog.w(TAG, "excludeRoute($addr/$prefixLen) skipped: ${err.message}")
                }
            }
        }

        applyPerAppProxyRules(builder, packageName, appScope)
    }

    internal fun applyPerAppProxyRules(
        builder: VpnService.Builder,
        packageName: String,
        settings: VpnSettings
    ) = applyPerAppProxyRules(builder, packageName, AppScopePlan(settings.perAppMode, settings.selectedAppPackages))

    internal fun applyPerAppProxyRules(
        builder: VpnService.Builder,
        packageName: String,
        appScope: AppScopePlan
    ) {
        when (appScope.mode) {
            PerAppProxyMode.ALL_APPS -> {
                // Always exclude OpsDeck itself so Xray's outbound sockets and SSH probes never loop on tun0
                runCatching { builder.addDisallowedApplication(packageName) }
            }
            PerAppProxyMode.BYPASS_SELECTED -> {
                runCatching { builder.addDisallowedApplication(packageName) }
                appScope.packages.forEach { pkg ->
                    if (pkg.isNotBlank()) runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
            PerAppProxyMode.ONLY_SELECTED -> {
                val allowed = resolveAllowedPackages(appScope.packages, packageName)
                var addedCount = 0
                if (allowed.isNotEmpty()) {
                    addedCount = allowed.count { pkg ->
                        runCatching { builder.addAllowedApplication(pkg) }.isSuccess
                    }
                }
                if (addedCount == 0) {
                    SafeLog.w(TAG, "Only-selected mode: 0 valid/installed apps selected; failing closed without establishing TUN")
                    throw IllegalStateException("\"Only chosen apps\" is on, but no installed app is chosen. Choose at least one in VPN > Apps.")
                }
            }
        }
    }

    /** Pure helper filtering out blank entries and OpsDeck's own package to prevent self-routing loops. */
    internal fun resolveAllowedPackages(selected: List<String>, selfPackageName: String): List<String> =
        selected.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != selfPackageName }
            .distinct()
            .toList()
}
