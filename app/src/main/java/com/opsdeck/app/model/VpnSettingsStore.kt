package com.opsdeck.app.model

import android.content.SharedPreferences
import android.os.Looper
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.CustomPerAppPreset
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.TrafficRoute
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.changedFrom
import com.opsdeck.app.vpn.cleanPlaceRoutes
import com.opsdeck.app.vpn.withPresentUsualRoutes
import com.opsdeck.app.vpn.withRoutesForNewServers
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The VPN settings: read once, kept in memory, and saved encrypted because they hold the links of all servers.
 *
 * Encrypting them takes the Android Keystore a moment, so a change made on the main thread is saved from another one.
 * The new settings count at once: everything in the app reads them here. Results of server tests are in [delays], so a
 * test does not encrypt and save every server again.
 */
internal class VpnSettingsStore(
    private val prefs: () -> SharedPreferences,
    private val delays: VpnDelayStore,
    private val readSaved: (String) -> SavedJson.Saved<VpnSettings>,
    private val isUnreadable: () -> Boolean
) {
    private class Write(val to: SharedPreferences, val settings: VpnSettings)

    fun load(): VpnSettings = cached ?: synchronized(lock) { cached ?: read() }

    private fun read(): VpnSettings {
        finishWriting()
        val defaultSeed = VpnSettings(profiles = DEFAULT_FLEET_VPN_PROFILES, activeProfileId = DEFAULT_FLEET_VPN_PROFILES.firstOrNull()?.id)
        val raw = prefs().getString(KEY, null) ?: return defaultSeed.also { if (!isUnreadable()) cached = it }
        val saved = readSaved(raw)
        isLost = saved.isDamaged && saved.value == null
        val decoded = saved.value ?: return defaultSeed.also { if (saved.isDamaged) cached = it }
        val settings = sanitize(decoded, withBuiltInServers(cleanProfiles(decoded.profiles)))
        // Versions before 1.1.0-rc.17 kept the test results in here. The next change saves the settings without them
        inStorage = settings.takeIf { it == decoded && it == VpnDelayStore.without(it) }
        return delays.into(settings).also { cached = it }
    }

    fun update(transform: (VpnSettings) -> VpnSettings): VpnSettings {
        val updated = synchronized(lock) {
            val current = load()
            val updated = transform(current).withRoutesForNewServers(current)
            if (updated == current) return current
            // Nothing of the saved text could be read. Without a new server there is nothing worth replacing it with
            if (isLost && updated.profiles == current.profiles) return updated
            put(updated)
            updated
        }
        write()
        return updated
    }

    fun change(base: VpnSettings, changed: VpnSettings): VpnSettings {
        val updated = synchronized(lock) { changed.changedFrom(base, onto = load()).also(::put) }
        write()
        return updated
    }

    fun save(settings: VpnSettings) {
        synchronized(lock) { put(settings) }
        write()
    }

    private fun put(settings: VpnSettings) {
        // These come from the defaults: the next load must read the stored ones again
        cached = settings.takeUnless { isUnreadable() }
        isLost = false
        delays.save(settings.profiles)
        val toStore = VpnDelayStore.without(settings)
        if (toStore != inStorage) {
            inStorage = toStore
            waiting.set(Write(prefs(), toStore))
        }
        onChanged()
    }

    private fun write() {
        if (waiting.get() == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) writer.execute { finishWriting() } else finishWriting()
    }

    private fun withBuiltInServers(profiles: List<VpnProfile>): List<VpnProfile> {
        val builtIn = DEFAULT_FLEET_VPN_PROFILES
        val builtinById = builtIn.associateBy { it.id }
        val backfilled = profiles.map { p ->
            val preset = builtinById[p.id] ?: return@map p
            p.copy(vlessUri = p.vlessUri.ifBlank { preset.vlessUri }, countryCode = p.countryCode.ifBlank { preset.countryCode })
        }
        if (prefs().getBoolean("vpn_builtin_9_seeded", false)) return backfilled
        prefs().edit().putBoolean("vpn_builtin_9_seeded", true).apply()
        // Only re-seed an empty list on first migration; a user who deleted every server keeps an empty list.
        if (backfilled.isEmpty()) return builtIn
        val haveIds = backfilled.map { it.id }.toSet()
        val haveUris = backfilled.map { it.vlessUri.trim() }.filter { it.isNotEmpty() }.toSet()
        return backfilled + builtIn.filter { it.id !in haveIds && it.vlessUri.trim() !in haveUris }
    }

    companion object {
        const val KEY = "xray_vpn_settings_json"

        // Shared by the process like the preferences behind it
        private val lock = Any()
        private val writeLock = Any()
        private val writer = Executors.newSingleThreadExecutor { task -> Thread(task, "vpn-settings").apply { isDaemon = true } }

        /** The latest settings that are not saved yet. An older change that still waits is not worth saving any more. */
        private val waiting = AtomicReference<Write?>(null)

        @Volatile
        private var cached: VpnSettings? = null

        /** What was saved last, without test results; null when that is not known. */
        @Volatile
        private var inStorage: VpnSettings? = null

        /** The saved text is broken as a whole, so [cached] holds the defaults. */
        @Volatile
        private var isLost = false

        private val _version = MutableStateFlow(0L)

        /** Another number after each change. */
        val version: StateFlow<Long> = _version.asStateFlow()

        fun onChanged() = _version.update { it + 1L }

        /** The stored values were replaced: the next load reads them again. */
        fun forget() {
            cached = null
            inStorage = null
            isLost = false
        }

        /** The storage opened late, and what was read so far are defaults. No change may be made to those meanwhile. */
        fun replaceStorage(replace: () -> Unit) {
            synchronized(lock) {
                finishWriting()
                replace()
                forget()
            }
            onChanged()
        }

        /** Returns when everything changed so far is in the preferences. */
        fun finishWriting() {
            synchronized(writeLock) {
                waiting.getAndSet(null)?.let(::store)
            }
        }

        private fun store(next: Write) {
            try {
                val encoded = FleetDataRepository.gson.toJson(next.settings)
                next.to.edit().putString(KEY, encoded).apply()
            } catch (e: Exception) {
                inStorage = null
                SafeLog.w("VpnSettingsStore", "VPN settings were not saved", e)
            }
        }

        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
        private fun cleanProfiles(profiles: List<VpnProfile?>?): List<VpnProfile> =
            (profiles ?: emptyList()).mapNotNull { rawProfile ->
                if (rawProfile == null) return@mapNotNull null
                val safeId = rawProfile.id ?: return@mapNotNull null
                rawProfile.copy(
                    id = safeId,
                    name = rawProfile.name ?: safeId,
                    vlessUri = rawProfile.vlessUri ?: "",
                    nodeHostname = rawProfile.nodeHostname ?: "",
                    countryCode = rawProfile.countryCode ?: "",
                    lastRealDelayMs = if (rawProfile.lastRealDelayMs == 0L) VpnServerSwitchEngine.DELAY_UNTESTED else rawProfile.lastRealDelayMs,
                    cdnAddressOverride = rawProfile.cdnAddressOverride ?: "",
                    cdnPortOverride = rawProfile.cdnPortOverride.coerceIn(0, 65535)
                )
            }

        /** An unknown kind (from a newer version) is left out, and a target has to be a country code or direct. */
        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
        private fun cleanTrafficRoutes(routes: List<TrafficRoute?>?): List<TrafficRoute>? =
            routes?.mapNotNull { route ->
                if (route == null || route.kind == null) return@mapNotNull null
                route.copy(
                    target = TrafficRoute.cleanTarget(route.target),
                    addedApps = cleanStrings(route.addedApps),
                    removedApps = cleanStrings(route.removedApps),
                    sites = cleanSites(route.sites)
                )
            }?.distinctBy { it.kind }

        private fun cleanSites(sites: List<String?>?): List<String> =
            cleanStrings(sites).mapNotNull { AdBlockListManager.normalizeCustomDomain(it) }.distinct()

        /** Gson fills lists without checking for nulls, and a hand-edited file may hold blanks and repeats. */
        @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
        private fun cleanStrings(values: List<String?>?): List<String> =
            values.orEmpty().mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }.distinct()

        fun sanitize(
            decoded: VpnSettings?,
            overrideProfiles: List<VpnProfile>? = null
        ): VpnSettings {
            val base = decoded ?: VpnSettings()
            val safeProfiles = overrideProfiles ?: cleanProfiles(base.profiles)
            val safeCustomPresets = (base.customPerAppPresets ?: emptyList()).mapNotNull { rawPreset ->
                if (rawPreset == null) return@mapNotNull null
                val safeId = (rawPreset.id ?: "").trim()
                val safeName = (rawPreset.name ?: "").trim()
                val safeMode = when (rawPreset.mode) {
                    PerAppProxyMode.BYPASS_SELECTED -> PerAppProxyMode.BYPASS_SELECTED
                    else -> PerAppProxyMode.ONLY_SELECTED
                }
                val safePackages = buildList {
                    for (pkg in (rawPreset.packages ?: emptyList())) {
                        val clean = (pkg ?: "").trim()
                        if (clean.isNotEmpty() && !contains(clean)) add(clean)
                    }
                }
                if (safeId.isEmpty() || safeName.isEmpty() || safePackages.isEmpty()) return@mapNotNull null
                CustomPerAppPreset(
                    id = safeId,
                    name = safeName,
                    mode = safeMode,
                    packages = safePackages
                )
            }.distinctBy { it.id }
            val safeBypassGeoIp = XrayConfigBuilder.normalizeGeoIpBypassCountries(
                buildList {
                    for (code in (base.bypassGeoIpCountries ?: emptyList())) {
                        val clean = (code ?: "").trim()
                        if (clean.isNotEmpty()) add(clean)
                    }
                }
            )
            return base.copy(
                profiles = safeProfiles,
                activeProfileId = base.activeProfileId ?: safeProfiles.firstOrNull()?.id,
                defaultRoutingMode = base.defaultRoutingMode ?: VpnRoutingMode.GLOBAL_NO_ROUTING,
                bypassGeoIpCountries = safeBypassGeoIp,
                enabledAdBlockListIds = base.enabledAdBlockListIds?.let(::cleanStrings) ?: AdBlockListManager.DEFAULT_ENABLED_LIST_IDS,
                customAdBlockListUrls = cleanStrings(base.customAdBlockListUrls),
                customBlockedDomains = cleanStrings(base.customBlockedDomains),
                customAllowedDomains = cleanStrings(base.customAllowedDomains),
                adBlockOnlyAllApps = base.adBlockOnlyAllApps ?: true,
                geositeAdsEnabled = base.geositeAdsEnabled ?: true,
                perAppMode = base.perAppMode ?: PerAppProxyMode.ALL_APPS,
                selectedAppPackages = cleanStrings(base.selectedAppPackages),
                onlyModeApps = base.onlyModeApps?.let(::cleanStrings),
                bypassModeApps = base.bypassModeApps?.let(::cleanStrings),
                chooserSwitchesOff = base.chooserSwitchesOff?.let(::cleanStrings),
                customPerAppPresets = safeCustomPresets,
                trafficRoutes = cleanTrafficRoutes(base.trafficRoutes),
                restSites = cleanSites(base.restSites),
                placeRoutes = cleanPlaceRoutes(base.placeRoutes),
                switchRule = base.switchRule ?: VpnServerSwitchRule.MANUAL_FAILOVER,
                preferredCountryCode = VpnServerSwitchEngine.twoLetterCode((base.preferredCountryCode ?: "").trim().uppercase()),
                autoCheckIntervalMinutes = VpnAutoCheckInterval.fromMinutes(base.autoCheckIntervalMinutes).minutes,
                hysteresisMarginMs = if (base.hysteresisMarginMs >= 10) base.hysteresisMarginMs else 40,
                probeTestUrl = base.probeTestUrl?.trim()?.takeIf { XrayConfigBuilder.isValidProbeTestUrl(it) } ?: VpnServerSwitchEngine.DEFAULT_PROBE_URL,
                tunnelMode = base.tunnelMode ?: VpnTunnelMode.TUN_VPN,
                tunMtu = if (base.tunMtu in listOf(1280, 1400, 1500)) base.tunMtu else VpnSettings().tunMtu,
                schemaVersion = VpnSettings.CURRENT_SCHEMA_VERSION
            ).let { if (base.schemaVersion < VpnSettings.SCHEMA_PRESENT_ROUTES) it.withPresentUsualRoutes() else it }
        }
    }
}
