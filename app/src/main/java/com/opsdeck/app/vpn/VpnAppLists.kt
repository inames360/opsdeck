package com.opsdeck.app.vpn

import java.util.UUID

/** Groups that make sense for this mode: Chinese apps go direct, and the ones blocked in China go through the VPN. */
fun PerAppProxyMode.appGroups(): List<PerAppPreset> = when (this) {
    PerAppProxyMode.ALL_APPS -> emptyList()
    PerAppProxyMode.ONLY_SELECTED -> PerAppPresets.ALL_BUILT_IN.filter { it.targetMode == this }
    PerAppProxyMode.BYPASS_SELECTED -> listOf(
        PerAppPresets.BYPASS_CN_LOCAL, PerAppPresets.BROWSERS, PerAppPresets.SOCIAL_CHAT, PerAppPresets.MEDIA_NEWS
    )
}

/**
 * Changes which apps use the VPN. "Only these" and "all except these" mean opposite things, so each mode has its own
 * list: the one in use is kept for later and the list of the new mode comes back.
 */
fun VpnSettings.withPerAppMode(mode: PerAppProxyMode): VpnSettings {
    if (mode == perAppMode) return this
    val kept = when (perAppMode) {
        PerAppProxyMode.ALL_APPS -> this
        PerAppProxyMode.ONLY_SELECTED -> copy(onlyModeApps = selectedAppPackages)
        PerAppProxyMode.BYPASS_SELECTED -> copy(bypassModeApps = selectedAppPackages)
    }
    val apps = when (mode) {
        PerAppProxyMode.ALL_APPS -> return kept.copy(perAppMode = mode)
        PerAppProxyMode.ONLY_SELECTED -> kept.onlyModeApps
        PerAppProxyMode.BYPASS_SELECTED -> kept.bypassModeApps
    }
    // Settings from before the lists were kept apart do not say which mode the list was made for
    val isUnknownList = kept.onlyModeApps == null && kept.bypassModeApps == null
    return kept.copy(perAppMode = mode, selectedAppPackages = apps ?: if (isUnknownList) selectedAppPackages else emptyList())
}

/** Adds the installed apps of [group] to the chosen ones, or takes them out. The mode stays as it is. */
fun VpnSettings.withAppGroup(group: PerAppPreset, installed: Set<String>, selfPackage: String, on: Boolean): VpnSettings {
    val apps = PerAppPresets.resolve(group, installed, selfPackage).packages
    return copy(selectedAppPackages = if (on) (selectedAppPackages + apps).distinct() else selectedAppPackages - apps.toSet())
}

/**
 * Uses the saved [list]. With [replace] off it is added to the chosen apps, unless the list was saved for the
 * other mode: "through the VPN" and "direct" are never mixed. Null when none of its apps is installed.
 */
fun VpnSettings.withSavedAppList(list: CustomPerAppPreset, installed: Set<String>, selfPackage: String, replace: Boolean): VpnSettings? {
    val result = PerAppPresets.applyCustomPackages(
        targetMode = list.mode,
        presetPackages = list.packages,
        currentMode = perAppMode,
        currentSelected = selectedAppPackages,
        installedPackages = installed,
        applyMode = if (replace) PerAppPresetApplyMode.REPLACE else PerAppPresetApplyMode.MERGE,
        selfPackageName = selfPackage
    )
    return if (result.matchedCount == 0) null else withPerAppMode(result.mode).copy(selectedAppPackages = result.packages)
}

/** Keeps the chosen apps and the mode under [name]. */
fun VpnSettings.withAppsSavedAs(name: String, selfPackage: String): VpnSettings {
    val apps = selectedAppPackages.map { it.trim() }.filter { it.isNotEmpty() && it != selfPackage }.distinct()
    if (apps.isEmpty() || name.isBlank()) return this
    val list = CustomPerAppPreset(
        id = "custom_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}",
        name = name.trim(),
        mode = if (perAppMode == PerAppProxyMode.BYPASS_SELECTED) perAppMode else PerAppProxyMode.ONLY_SELECTED,
        packages = apps
    )
    return copy(customPerAppPresets = customPerAppPresets + list)
}
