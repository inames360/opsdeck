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
    return if (result.matchedCount == 0) null else copy(perAppMode = result.mode, selectedAppPackages = result.packages)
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
