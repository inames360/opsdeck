package com.opsdeck.app.vpn

import android.content.Context
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import androidx.core.content.edit
import android.os.Build
import com.opsdeck.app.model.SafeLog
import java.io.File
import java.util.Locale
import kotlinx.coroutines.delay
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.SecureRandom

/**
 * Pure runtime helpers extracted from [OpsDeckVpnService] to keep the Android [android.net.VpnService]
 * class focused on tunnel lifecycle orchestration while keeping geo-asset extraction and byte/rate
 * formatting independently testable.
 */
object VpnServiceRuntimeSupport {
    private const val TAG = "OpsDeckVpnService"
    private val GEO_ASSETS = listOf("geoip.dat", "geosite.dat")
    private const val RUNTIME_PREFS = "opsdeck_vpn_runtime"
    private const val KEY_USER_WANTS_VPN = "user_wants_vpn"

    /** Set on every user/system start, cleared on an explicit stop or revoke; drives the sticky restart. */
    internal fun setUserWantsVpn(context: Context, on: Boolean) {
        context.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_USER_WANTS_VPN, on) }
    }

    internal fun userWantsVpn(context: Context): Boolean =
        context.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_USER_WANTS_VPN, false)

    /**
     * Action for onStartCommand. A null intent is Android restarting the sticky service after it killed
     * the process: reconnect (saved profile and mode) only if the user still wants the VPN on.
     */
    internal fun resolveStartAction(intentAction: String?, intentIsNull: Boolean, userWantsVpn: Boolean): String? =
        if (intentIsNull) (if (userWantsVpn) VpnService.SERVICE_INTERFACE else null) else intentAction

    /**
     * Copies bundled `geoip.dat` and `geosite.dat` from `libv2ray.aar` APK assets into `filesDir` once
     * so Xray-core always finds them at `xray.location.asset` without relying on `mobasset`.
     */
    fun ensureGeoAssetsExtracted(context: Context, filesDir: File) {
        val appCtx = context.applicationContext ?: context
        // Re-copy after an app update so a newer bundled geosite (ads list) replaces the first-install copy.
        val installStamp = runCatching {
            @Suppress("DEPRECATION")
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).lastUpdateTime.toString()
        }.getOrDefault("")
        val stampFile = File(filesDir, "geo_assets.stamp")
        // The sizes are in the stamp too: Xray refuses to start with a file that was cut off
        fun currentStamp() = installStamp + GEO_ASSETS.joinToString("") { "|${File(filesDir, it).length()}" }
        val stale = installStamp.isNotEmpty() && runCatching { stampFile.readText() }.getOrDefault("") != currentStamp()
        var allCopied = true
        GEO_ASSETS.forEach { assetName ->
            val outFile = File(filesDir, assetName)
            if (!stale && outFile.exists() && outFile.length() > 0L) return@forEach
            runCatching {
                filesDir.mkdirs()
                val tmpFile = File.createTempFile(assetName, ".tmp", filesDir)
                try {
                    appCtx.assets.open(assetName).use { input ->
                        tmpFile.outputStream().use { output ->
                            input.copyTo(output, bufferSize = 32 * 1024)
                        }
                    }
                    if (tmpFile.length() > 0L && !tmpFile.renameTo(outFile)) {
                        tmpFile.copyTo(outFile, overwrite = true)
                    }
                } finally {
                    if (tmpFile.exists()) tmpFile.delete()
                }
            }.onFailure { err ->
                allCopied = false
                SafeLog.w(TAG, "Geo asset $assetName not copied: ${err.message}")
            }
        }
        if (stale && allCopied) runCatching { stampFile.writeText(currentStamp()) }
    }

    fun formatRate(bytesPerSec: Long): String = "${formatBytes(bytesPerSec)}/s"

    fun formatCompactRate(bytesPerSec: Long): String = "${formatCompactBytes(bytesPerSec)}/s"

    fun formatCompactBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1_073_741_824L -> String.format(Locale.US, "%.1fGB", b / 1_073_741_824.0)
            b >= 1_048_576L -> String.format(Locale.US, "%.1fMB", b / 1_048_576.0)
            b >= 1_024L -> String.format(Locale.US, "%.0fKB", b / 1_024.0)
            else -> "${b}B"
        }
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1_073_741_824L -> String.format(Locale.US, "%.1f GB", b / 1_073_741_824.0)
            b >= 1_048_576L -> String.format(Locale.US, "%.1f MB", b / 1_048_576.0)
            b >= 1_024L -> String.format(Locale.US, "%.0f KB", b / 1_024.0)
            else -> "$b B"
        }
    }

    internal data class LanProxyPorts(val socksPort: Int = 0, val httpPort: Int = 0) {
        val isActive: Boolean get() = socksPort > 0 && httpPort > 0
        val portSet: Set<Int> get() = if (isActive) setOf(socksPort, httpPort) else emptySet()
    }

    private fun canBindPort(addr: InetAddress, port: Int): Boolean =
        runCatching {
            ServerSocket().use { sock ->
                sock.reuseAddress = true
                sock.bind(InetSocketAddress(addr, port), 1)
                true
            }
        }.getOrDefault(false)

    private fun pickFreePort(addr: InetAddress, avoidPorts: Set<Int>, fallback: Int): Int {
        repeat(3) {
            val port = runCatching { ServerSocket(0, 1, addr).use { it.localPort } }.getOrDefault(0)
            if (port in 1024..65535 && port !in avoidPorts) return port
        }
        var candidate = fallback
        while (candidate in avoidPorts && candidate < 65535) candidate++
        return candidate
    }

    internal data class SessionProxyEndpoints(
        val lanPorts: LanProxyPorts,
        val localHttp: OpsDeckVpnService.LocalHttpProxyEndpoint,
        val localSocksPort: Int
    ) {
        val allPorts: Set<Int> get() = lanPorts.portSet + localHttp.port + localSocksPort
    }

    /** Whether nothing listens on the ports of [endpoints] now. */
    internal fun areFree(endpoints: SessionProxyEndpoints): Boolean {
        val lan = endpoints.lanPorts.portSet
        val everywhere = InetAddress.getByName("0.0.0.0")
        val loopback = InetAddress.getByName("127.0.0.1")
        return endpoints.allPorts.all { canBindPort(if (it in lan) everywhere else loopback, it) }
    }

    /** [ownPorts] count as free: the connection that uses them ends before the new one starts. */
    internal fun allocateSessionProxyEndpoints(
        allowLanProxy: Boolean,
        isAdBlockOnly: Boolean,
        isProxyOnly: Boolean,
        ownPorts: Set<Int> = emptySet()
    ): SessionProxyEndpoints {
        val lanPorts = selectLanProxyPorts(allowLanProxy, isProxyOnly, ownPorts)
        return when {
            isAdBlockOnly -> SessionProxyEndpoints(lanPorts, OpsDeckVpnService.LocalHttpProxyEndpoint(10809), 10808)
            isProxyOnly && lanPorts.isActive -> SessionProxyEndpoints(
                lanPorts = lanPorts,
                localHttp = OpsDeckVpnService.LocalHttpProxyEndpoint(lanPorts.httpPort),
                localSocksPort = lanPorts.socksPort
            )
            isProxyOnly -> {
                val http = selectLocalHttpProxyEndpoint(isProxyOnly = true, ownPorts = ownPorts)
                val socks = selectLocalSocksPort(isProxyOnly = true, avoidPorts = setOf(http.port), ownPorts = ownPorts)
                SessionProxyEndpoints(lanPorts, http, socks)
            }
            else -> {
                val http = selectLocalHttpProxyEndpoint(isProxyOnly = false, avoidPorts = lanPorts.portSet, ownPorts = ownPorts)
                val socks = selectLocalSocksPort(isProxyOnly = false, avoidPorts = lanPorts.portSet + http.port, ownPorts = ownPorts)
                SessionProxyEndpoints(lanPorts, http, socks)
            }
        }
    }

    /** Allocates LAN-exposed SOCKS5/HTTP ports when sharing VPN to hotspot/LAN devices. */
    internal fun selectLanProxyPorts(allowLanProxy: Boolean, isProxyOnly: Boolean, ownPorts: Set<Int> = emptySet()): LanProxyPorts {
        if (!allowLanProxy) return LanProxyPorts()
        val wildcard = InetAddress.getByName("0.0.0.0")
        val socksPort = if (10808 in ownPorts || canBindPort(wildcard, 10808)) 10808 else pickFreePort(wildcard, emptySet(), 10818)
        val httpPort = if (10809 != socksPort && (10809 in ownPorts || canBindPort(wildcard, 10809))) {
            10809
        } else {
            pickFreePort(wildcard, setOf(socksPort), 10819)
        }
        return LanProxyPorts(socksPort = socksPort, httpPort = httpPort)
    }

    /** Prefers :10808 and falls back to a free port if busy or reserved (including in Proxy Only mode). */
    internal fun selectLocalSocksPort(isProxyOnly: Boolean, avoidPorts: Set<Int> = emptySet(), ownPorts: Set<Int> = emptySet()): Int {
        val bindAddr = InetAddress.getByName("127.0.0.1")
        if (10808 !in avoidPorts && (10808 in ownPorts || canBindPort(bindAddr, 10808))) return 10808
        return pickFreePort(bindAddr, avoidPorts, fallback = if (isProxyOnly) 10818 else 10808)
    }

    internal fun selectLocalHttpProxyEndpoint(
        isProxyOnly: Boolean,
        avoidPorts: Set<Int> = emptySet(),
        ownPorts: Set<Int> = emptySet()
    ): OpsDeckVpnService.LocalHttpProxyEndpoint {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = if (10809 !in avoidPorts && (10809 in ownPorts || canBindPort(loopback, 10809))) {
            10809
        } else {
            pickFreePort(loopback, avoidPorts, fallback = if (isProxyOnly) 10819 else 10809)
        }
        if (isProxyOnly) return OpsDeckVpnService.LocalHttpProxyEndpoint(port = port)
        val secretBytes = ByteArray(12)
        SecureRandom().nextBytes(secretBytes)
        val password = secretBytes.joinToString("") { "%02x".format(it) }
        return OpsDeckVpnService.LocalHttpProxyEndpoint(port = port, username = "sbx", password = password, sshUsername = "sbx-ssh")
    }

    internal const val STALE_NEGATIVE_CACHE_MAX_AGE_MS = 90_000L

    internal suspend fun probeLiveTunnelDelay(
        primaryUrl: String,
        coreGeneration: Long? = null,
        extraRetryOnPrimary: Boolean = false,
        retrySettleMs: Long = 1_200L,
        isStillLive: () -> Boolean = { true }
    ): Long {
        val url = primaryUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL }
        val first = XrayCoreBridge.measureDelay(url, expectedGeneration = coreGeneration)
        if (first > 0L || !isStillLive()) return first
        val coreMatches = XrayCoreBridge.isRunning() &&
            (coreGeneration == null || XrayCoreBridge.currentGeneration() == coreGeneration)
        if (!coreMatches) return first
        delay(retrySettleMs)
        if (!isStillLive()) return -1L
        val fallbackUrl = if (url == VpnServerSwitchEngine.FALLBACK_PROBE_URL) {
            VpnServerSwitchEngine.DEFAULT_PROBE_URL
        } else {
            VpnServerSwitchEngine.FALLBACK_PROBE_URL
        }
        val second = XrayCoreBridge.measureDelay(fallbackUrl, expectedGeneration = coreGeneration)
        if (second > 0L || !extraRetryOnPrimary || !isStillLive()) return second
        delay(1_500L)
        if (!isStillLive()) return -1L
        return XrayCoreBridge.measureDelay(url, expectedGeneration = coreGeneration)
    }

    internal suspend fun probePostConnectDelay(
        testUrl: String,
        rule: VpnServerSwitchRule,
        coreGeneration: Long? = null,
        isStillLive: () -> Boolean
    ): Long {
        delay(VpnHealthPolicy.postConnectProbeDelayMs(rule))
        if (!isStillLive()) return -1L
        return probeLiveTunnelDelay(
            primaryUrl = testUrl,
            coreGeneration = coreGeneration,
            extraRetryOnPrimary = false,
            retrySettleMs = 900L,
            isStillLive = isStillLive
        )
    }

    internal data class InitialProfileResolution(
        val profile: VpnProfile?,
        val switchReason: String,
        val initialMeasuredDelay: Long,
        val persistActiveProfileId: String? = null
    )

    /**
     * Resolves the initial VPN profile to connect for [startTunnel] using cached latencies and the active
     * [VpnServerSwitchRule], preserving untested user selections for failover/sticky rules.
     */
    internal fun resolveInitialProfile(
        settings: VpnSettings,
        requestedProfileId: String?,
        isAdBlockOnly: Boolean,
        honorSwitchRule: Boolean,
        switchReason: String,
        nowMs: Long = System.currentTimeMillis(),
        experience: ServerExperience = ServerExperience()
    ): InitialProfileResolution {
        if (isAdBlockOnly) {
            return InitialProfileResolution(
                profile = VpnProfile(id = OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, name = "Ads only", vlessUri = ""),
                switchReason = switchReason,
                initialMeasuredDelay = -1L
            )
        }
        var profile = settings.profiles.find { it.id == requestedProfileId } ?: settings.activeProfile
        var resolvedReason = switchReason
        var initialMeasuredDelay = -1L
        var persistId: String? = null

        val syncedProfiles = settings.profiles.filter { VpnServerSwitchEngine.isSyncedProfile(it) }
        val cachedDelays = syncedProfiles.associate { p ->
            val staleNegative = p.lastRealDelayMs <= 0L &&
                (p.lastDelayCheckedAtMs <= 0L || (nowMs - p.lastDelayCheckedAtMs) > STALE_NEGATIVE_CACHE_MAX_AGE_MS)
            p.id to if (staleNegative) VpnServerSwitchEngine.DELAY_UNTESTED else p.lastRealDelayMs
        }
        val selectedProfile = profile
        val selectedSynced = selectedProfile != null && VpnServerSwitchEngine.isSyncedProfile(selectedProfile)
        val keepManualSelection = selectedSynced && (
            settings.switchRule == VpnServerSwitchRule.MANUAL_FAILOVER ||
                (settings.switchRule == VpnServerSwitchRule.SMART_STICKY &&
                    (cachedDelays[selectedProfile.id] ?: VpnServerSwitchEngine.DELAY_UNTESTED) == VpnServerSwitchEngine.DELAY_UNTESTED)
            )
        if (honorSwitchRule && settings.switchRule != VpnServerSwitchRule.MANUAL_STRICT && !keepManualSelection) {
            if (cachedDelays.values.any { it > 0L }) {
                val decision = VpnServerSwitchEngine.evaluateSwitchRule(
                    settings = settings,
                    currentProfileId = profile?.id,
                    measuredDelaysMs = cachedDelays,
                    experience = experience
                )
                val chosen = decision.targetProfile ?: profile
                if (chosen != null) {
                    profile = chosen
                    resolvedReason = decision.reason
                    initialMeasuredDelay = chosen.lastRealDelayMs
                    if (settings.activeProfileId != chosen.id) persistId = chosen.id
                }
            } else if (settings.switchRule.usesCountry) {
                val targetCountry = VpnServerSwitchEngine.normalizedPreferredCountry(settings)
                val countryMatch = syncedProfiles.firstOrNull {
                    VpnServerSwitchEngine.inferCountryCode(it) == targetCountry
                }
                if (countryMatch != null && countryMatch.id != profile?.id) {
                    profile = countryMatch
                    resolvedReason = "Country ($targetCountry): ${countryMatch.name}"
                    persistId = countryMatch.id
                }
            }
        }
        if (honorSwitchRule &&
            settings.switchRule != VpnServerSwitchRule.MANUAL_STRICT &&
            !keepManualSelection &&
            (profile == null || !VpnServerSwitchEngine.isSyncedProfile(profile) ||
                (settings.switchRule != VpnServerSwitchRule.COUNTRY_BEST && VpnServerSwitchEngine.isSkippedByAutoSwitch(settings, profile)))
        ) {
            val fallback = settings.profiles.firstOrNull {
                VpnServerSwitchEngine.isSyncedProfile(it) && !VpnServerSwitchEngine.isSkippedByAutoSwitch(settings, it)
            }
            if (fallback != null && fallback.id != profile?.id) {
                profile = fallback
                resolvedReason = "Auto-selected synced server: ${fallback.name}"
                persistId = fallback.id
            }
        }
        return InitialProfileResolution(
            profile = profile,
            switchReason = resolvedReason,
            initialMeasuredDelay = initialMeasuredDelay,
            persistActiveProfileId = persistId
        )
    }

    internal data class TrafficNotificationPayload(
        val notifKey: String,
        val compactLine: String,
        val inboxLines: List<String>
    )

    internal fun buildTrafficNotificationPayload(
        sample: VpnTrafficTracker.TrafficSample,
        /** "No VPN" in the language of the phone. */
        withoutVpn: String
    ): TrafficNotificationPayload {
        val pDown = formatCompactRate(sample.proxyRxBytesPerSec)
        val pUp = formatCompactRate(sample.proxyTxBytesPerSec)
        val dDown = formatCompactRate(sample.directRxBytesPerSec)
        val dUp = formatCompactRate(sample.directTxBytesPerSec)
        val pTot = formatCompactBytes(sample.proxyTotalRxBytes + sample.proxyTotalTxBytes)
        val dTot = formatCompactBytes(sample.directTotalRxBytes + sample.directTotalTxBytes)
        val compactLine = "VPN ↓$pDown ↑$pUp · $withoutVpn ↓$dDown ↑$dUp"
        return TrafficNotificationPayload(
            notifKey = "$compactLine|$pTot|$dTot",
            compactLine = compactLine,
            inboxLines = listOf(
                "VPN  ↓$pDown  ↑$pUp  ·  $pTot",
                "$withoutVpn  ↓$dDown  ↑$dUp  ·  $dTot"
            )
        )
    }

    internal fun launchStartVpn(context: Context, profileId: String?, honorSwitchRule: Boolean, unattended: Boolean) {
        val intent = Intent(context, OpsDeckVpnService::class.java).apply {
            action = OpsDeckVpnService.ACTION_START
            if (profileId != null) putExtra(OpsDeckVpnService.EXTRA_PROFILE_ID, profileId)
            putExtra(OpsDeckVpnService.EXTRA_HONOR_SWITCH_RULE, honorSwitchRule)
            putExtra(OpsDeckVpnService.EXTRA_UNATTENDED, unattended)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    internal fun launchStopVpn(context: Context, onFallbackDisconnected: () -> Unit) {
        val intent = Intent(context, OpsDeckVpnService::class.java).apply {
            action = OpsDeckVpnService.ACTION_STOP
        }
        runCatching { context.startService(intent) }.onFailure {
            XrayCoreBridge.stopAsync()
            onFallbackDisconnected()
        }
    }

    internal fun applyMeasuredDelaySnapshot(
        current: VpnRuntimeSnapshot,
        delayMs: Long
    ): Pair<VpnRuntimeSnapshot, Boolean> = if (
        // Ads only has no server, and no later check that would set a bad result back
        current.state == VpnConnectionState.CONNECTED && current.activeProfileId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
    ) {
        val health = VpnHealthPolicy.healthForProbe(delayMs)
        current.copy(lastDelayMs = delayMs, health = health) to (health == VpnHealth.DEGRADED)
    } else {
        current.copy(lastDelayMs = delayMs) to false
    }

    internal fun promoteToForeground(
        service: Service,
        profileName: String,
        adBlockOn: Boolean,
        carriesOnly: List<TrafficKind>?,
        routeLines: List<String>
    ) = showForeground(service, VpnNotificationFactory.buildForegroundNotification(service, profileName, adBlockOn, carriesOnly, routeLines))

    /** The same card while there is no connection: [title] and [status] say so. */
    internal fun promoteWithoutConnection(service: Service, title: String, status: String) =
        showForeground(service, VpnNotificationFactory.build(service, title, subText = "", contentText = status))

    private fun showForeground(service: Service, notification: android.app.Notification) {
        VpnNotificationFactory.ensureChannel(service)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            service.startForeground(VpnNotificationFactory.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            service.startForeground(VpnNotificationFactory.NOTIFICATION_ID, notification)
        }
    }

    internal fun disconnectedSnapshot(statusMessage: String): VpnRuntimeSnapshot =
        VpnRuntimeSnapshot(
            state = VpnConnectionState.DISCONNECTED,
            statusMessage = statusMessage,
            coreVersion = XrayCoreBridge.coreVersion()
        )

    internal data class AdBlockRuntimeInputs(
        val cachedFilterDomains: List<String>,
        val hkAdFreeEnabled: Boolean,
        val includeGeositeAds: Boolean,
        val totalDomainCount: Int,
        /** The geosite rule DNS blocks with; null = block those ads only when a connection opens. */
        val geositeSinkholeRule: String? = if (includeGeositeAds) XrayConfigBuilder.GEOSITE_ADS_RULE else null,
        val blockedRegexPatterns: List<String> = emptyList(),
        /** Allowed domains found in `geosite:cn`, resolved only when an allowlist exists. */
        val cnAllowedDomains: Set<String> = emptySet(),
        /** Allowed domains of AI services, resolved only while those have a way out of their own. */
        val aiAllowedDomains: Set<String> = emptySet()
    )

    internal fun resolveAdBlockRuntimeInputs(
        context: Context,
        settings: VpnSettings,
        adBlockOn: Boolean
    ): AdBlockRuntimeInputs {
        if (!adBlockOn) return AdBlockRuntimeInputs(emptyList(), false, false, 0)
        val appCtx = context.applicationContext ?: context
        val cachedFilterDomains = AdBlockListManager.loadCachedDomains(
            context = appCtx,
            enabledListIds = settings.enabledAdBlockListIds,
            customUrls = settings.customAdBlockListUrls,
            customAllowedDomains = settings.effectiveAllowedDomains
        )
        val hkAdFreeEnabled = AdBlockListManager.LIST_GLOBAL_AD_FREE in settings.enabledAdBlockListIds
        val cnAdFreeEnabled = AdBlockListManager.LIST_CN_AD_FREE in settings.enabledAdBlockListIds
        val blockedRegexPatterns = if (cnAdFreeEnabled) AdBlockListManager.BUILTIN_CN_REGEX_PATTERNS else emptyList()
        val geositeAdsOn = settings.effectiveGeositeAdsEnabled
        val allowedSet = settings.effectiveAllowedDomains.mapNotNull { AdBlockListManager.normalizeCustomDomain(it) }.toSet()
        val merged = LinkedHashSet<String>()
        if (hkAdFreeEnabled) merged.addAll(XrayConfigBuilder.DEFAULT_ADBLOCK_DOMAINS)
        merged.addAll(cachedFilterDomains)
        merged.addAll(settings.customBlockedDomains)
        val listDomainCount = if (allowedSet.isEmpty()) {
            merged.size
        } else {
            AdBlockListManager.applyAllowlistFilter(merged, allowedSet).size
        }
        val geosite = if (geositeAdsOn) GeositeAdsReader.prepareAdsRuntime(appCtx, allowedSet) else GeositeAdsReader.AdsRuntime(0, null)
        // Global mode never bypasses China, so skip the geosite scan there.
        val mayBypassChina = settings.usesTrafficRoutes || settings.defaultRoutingMode != VpnRoutingMode.GLOBAL_NO_ROUTING ||
            settings.profiles.any { it.routingModeOverride != null }
        val totalDomainCount = listDomainCount + blockedRegexPatterns.size + geosite.count
        return AdBlockRuntimeInputs(
            cachedFilterDomains = cachedFilterDomains,
            hkAdFreeEnabled = hkAdFreeEnabled,
            includeGeositeAds = geositeAdsOn,
            totalDomainCount = totalDomainCount,
            geositeSinkholeRule = geosite.sinkholeRule,
            blockedRegexPatterns = blockedRegexPatterns,
            cnAllowedDomains = if (mayBypassChina) GeositeAdsReader.findCnDomains(appCtx, allowedSet) else emptySet(),
            aiAllowedDomains = if (settings.usesTrafficRoutes) GeositeAdsReader.findAiDomains(appCtx, allowedSet) else emptySet()
        )
    }
}
