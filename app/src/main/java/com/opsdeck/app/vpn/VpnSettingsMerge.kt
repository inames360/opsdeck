package com.opsdeck.app.vpn

/**
 * A screen shows [base] and the user makes these settings of it. Meanwhile the service may have saved [onto], with
 * another server in use for example. The result has the change of the user, and everything else as it is now.
 *
 * A new setting needs a line here; `VpnSettingsMergeTest` fails without it.
 */
internal fun VpnSettings.changedFrom(base: VpnSettings, onto: VpnSettings): VpnSettings {
    if (base == onto) return this
    fun <T> pick(of: (VpnSettings) -> T): T = if (of(this) != of(base)) of(this) else of(onto)
    return VpnSettings(
        profiles = if (profiles == base.profiles) onto.profiles else profiles.withNewerTests(onto.profiles),
        activeProfileId = pick { it.activeProfileId },
        defaultRoutingMode = pick { it.defaultRoutingMode },
        bypassGeoIpCountries = pick { it.bypassGeoIpCountries },
        adBlockEnabled = pick { it.adBlockEnabled },
        adBlockOnlyMode = pick { it.adBlockOnlyMode },
        adBlockOnlyAllApps = pick { it.adBlockOnlyAllApps },
        geositeAdsEnabled = pick { it.geositeAdsEnabled },
        strictAdBlockDnsGuard = pick { it.strictAdBlockDnsGuard },
        adBlockAutoApplyRefresh = pick { it.adBlockAutoApplyRefresh },
        useAdBlockDns = pick { it.useAdBlockDns },
        enabledAdBlockListIds = pick { it.enabledAdBlockListIds },
        customAdBlockListUrls = pick { it.customAdBlockListUrls },
        adBlockLastUpdatedMs = pick { it.adBlockLastUpdatedMs },
        customBlockedDomains = pick { it.customBlockedDomains },
        customAllowedDomains = pick { it.customAllowedDomains },
        keepPushServices = pick { it.keepPushServices },
        perAppMode = pick { it.perAppMode },
        selectedAppPackages = pick { it.selectedAppPackages },
        onlyModeApps = pick { it.onlyModeApps },
        bypassModeApps = pick { it.bypassModeApps },
        customPerAppPresets = pick { it.customPerAppPresets },
        trafficRoutesEnabled = pick { it.trafficRoutesEnabled },
        trafficRoutes = pick { it.trafficRoutes },
        restSites = pick { it.restSites },
        restDirect = pick { it.restDirect },
        onlyChosenCountries = pick { it.onlyChosenCountries },
        place = pick { it.place },
        placeRoutes = pick { it.placeRoutes },
        placeKept = pick { it.placeKept },
        lowPowerBatteryMode = pick { it.lowPowerBatteryMode },
        showLiveMetricsNotification = pick { it.showLiveMetricsNotification },
        autoConnectOnBoot = pick { it.autoConnectOnBoot },
        switchRule = pick { it.switchRule },
        chooserSwitchesOff = pick { it.chooserSwitchesOff },
        preferredCountryCode = pick { it.preferredCountryCode },
        autoSwitchSkipHkCn = pick { it.autoSwitchSkipHkCn },
        autoCheckIntervalMinutes = pick { it.autoCheckIntervalMinutes },
        hysteresisMarginMs = pick { it.hysteresisMarginMs },
        probeTestUrl = pick { it.probeTestUrl },
        tunnelMode = pick { it.tunnelMode },
        tunMtu = pick { it.tunMtu },
        allowLanProxy = pick { it.allowLanProxy },
        schemaVersion = pick { it.schemaVersion }
    )
}

private fun List<VpnProfile>.withNewerTests(current: List<VpnProfile>): List<VpnProfile> {
    val tested = current.associateBy { it.id }
    return map { server ->
        val now = tested[server.id]
        if (now == null || now.vlessUri != server.vlessUri || now.lastDelayCheckedAtMs <= server.lastDelayCheckedAtMs) server
        else server.copy(lastRealDelayMs = now.lastRealDelayMs, lastDelayCheckedAtMs = now.lastDelayCheckedAtMs)
    }
}
