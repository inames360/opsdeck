package com.opsdeck.app.ui.vpn

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.config.VpnImportSignal
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.vpn.AdBlockDomainInspection
import com.opsdeck.app.vpn.AdBlockDomainInspector
import com.opsdeck.app.vpn.AdBlockListAttempts
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.GeositeAdsReader
import com.opsdeck.app.vpn.NoVpnServerOnNodeException
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.RealitySniServerUpdater
import com.opsdeck.app.vpn.ServerMemory
import com.opsdeck.app.vpn.VlessSshFetcher
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnLatencyHistoryStore
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSubscriptionImporter
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.XrayCoreBridge
import com.opsdeck.app.vpn.withNodeServers
import com.opsdeck.app.vpn.withPickedServer
import com.opsdeck.app.vpn.withRoutesForNewServers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val isSystem: Boolean
)

@Immutable
data class VpnUiState(
    val settings: VpnSettings = VpnSettings(),
    val cachedCountsByListId: Map<String, Int> = emptyMap(),
    val cachedEligibleByListId: Map<String, Int> = emptyMap(),
    val installedApps: List<InstalledAppItem> = emptyList(),
    val isLoadingApps: Boolean = false,
    val isUpdatingLists: Boolean = false,
    val syncingProfileIds: Set<String> = emptySet(),
    val isSyncingAll: Boolean = false,
    val isProbingDelays: Boolean = false,
    val isImportingSubscription: Boolean = false,
    val hasPendingConfigChanges: Boolean = false,
    val adBlockListErrors: Map<String, String> = emptyMap(),
    /** Lists whose last download failed, also one in the background. */
    val failedListIds: Set<String> = emptySet(),
    /** Lists with a copy on the phone, also one that adds no new domain. */
    val downloadedListIds: Set<String> = emptySet(),
    val adBlockCapReached: Boolean = false,
    val geositeAdsCount: Int = 0,
    val domainInspection: AdBlockDomainInspection? = null,
    val isInspectingDomain: Boolean = false
)

/** What stands in the way of a connection, or that nothing does. */
internal sealed interface ConnectCheck {
    data object NoServer : ConnectCheck
    data class NeedsLink(val server: VpnProfile) : ConnectCheck
    data class Unsupported(val server: VpnProfile, val reason: String) : ConnectCheck

    /** The choice is saved. [usesAndroidVpn]: Android has to allow it before the start. */
    data class Ready(val profileId: String, val usesAndroidVpn: Boolean) : ConnectCheck
}

/** What came of a text with links of servers. */
internal sealed interface LinkImport {
    data object NoLink : LinkImport

    /** [count] servers were added or got a changed link. */
    data class Imported(val count: Int) : LinkImport

    /** Nothing is new, and [server] is the one of the first link. */
    data class AlreadySaved(val server: VpnProfile) : LinkImport
    data object AllSaved : LinkImport
}

/**
 * Phase 2 Feature ViewModel for the VPN tab & VPN Config page.
 *
 * Owns settings persistence, reactive sync with [SecurityPreferences.vpnSettingsVersion],
 * cached installed-app lists, AdBlock domain counts, and concurrent SSH VLESS syncing so
 * switching tabs or rotating the device never cancels active syncs or reloads 150+ apps.
 */
class VpnViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefs = com.opsdeck.app.model.AppContainer.get(appContext).securityPreferences

    private var isRefreshingApps = false

    private val _uiState = MutableStateFlow(VpnUiState(settings = prefs.loadVpnSettings()))
    val uiState: StateFlow<VpnUiState> = _uiState.asStateFlow()

    val connectionState: StateFlow<VpnConnectionState> =
        OpsDeckVpnService.state
            .map { it.state }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, OpsDeckVpnService.state.value.state)

    val lastSwitchReason: StateFlow<String> =
        OpsDeckVpnService.state
            .map { it.lastSwitchReason }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, OpsDeckVpnService.state.value.lastSwitchReason)

    init {
        viewModelScope.launch {
            SecurityPreferences.vpnSettingsVersion.collect {
                val fresh = withContext(Dispatchers.IO) { prefs.loadVpnSettings() }
                _uiState.update { it.copy(settings = fresh) }
            }
        }
        viewModelScope.launch {
            OpsDeckVpnService.state.collect { snapshot ->
                if (snapshot.state == VpnConnectionState.DISCONNECTED || snapshot.state == VpnConnectionState.ERROR) VpnImportSignal.clear()
            }
        }
        viewModelScope.launch {
            combine(VpnImportSignal.changedDuringSession, OpsDeckVpnService.state) { changed, vpn -> VpnImportSignal.isWaiting(changed, vpn) }
                .distinctUntilChanged()
                .collect { isWaiting -> _uiState.update { it.copy(hasPendingConfigChanges = isWaiting) } }
        }
        viewModelScope.launch {
            com.opsdeck.app.work.FleetWorkScheduler
                .observeAdBlockRefreshTimestamp(appContext)
                .collect {
                    val fresh = withContext(Dispatchers.IO) { prefs.loadVpnSettings() }
                    _uiState.update { it.copy(settings = fresh) }
                    refreshAdBlockCounts()
                }
        }
        viewModelScope.launch(Dispatchers.IO) { VpnLatencyHistoryStore.init(appContext) }
        refreshAdBlockCounts()
    }

    fun persistSettings(changed: VpnSettings, markDirtyIfConnected: Boolean = true) {
        val previousSettings = _uiState.value.settings
        val updated = changed.withRoutesForNewServers(previousSettings)
        val previousAdBlockEnabled = previousSettings.usesAdBlockLists()
        val previousLowPowerBatteryMode = previousSettings.lowPowerBatteryMode
        val currentVpnState = OpsDeckVpnService.state.value.state
        val isActiveTunnel = currentVpnState == VpnConnectionState.CONNECTED || currentVpnState == VpnConnectionState.CONNECTING
        // A new server can bring a route with it, and the running core does not know that one
        val dirty = isActiveTunnel && (markDirtyIfConnected || updated.trafficRoutes != changed.trafficRoutes)
        _uiState.update { it.copy(settings = updated) }
        if (dirty) VpnImportSignal.markChanged()
        // Counts at once for the whole app, so the service never reads an older state. What it saved itself stays
        val saved = prefs.changeVpnSettings(base = previousSettings, changed = updated)
        if (saved != updated) _uiState.update { it.copy(settings = saved) }
        OpsDeckVpnService.notifyAutoSwitchSettingsChanged()
        val listsChanged = updated.enabledAdBlockListIds != previousSettings.enabledAdBlockListIds ||
            updated.customAdBlockListUrls != previousSettings.customAdBlockListUrls
        if (updated.customAdBlockListUrls != previousSettings.customAdBlockListUrls) {
            viewModelScope.launch(Dispatchers.IO) {
                AdBlockListManager.pruneUnusedCustomCaches(appContext, updated.customAdBlockListUrls)
            }
        }
        val rulesChanged = listsChanged ||
            updated.effectiveAllowedDomains != previousSettings.effectiveAllowedDomains ||
            updated.customBlockedDomains != previousSettings.customBlockedDomains ||
            updated.effectiveGeositeAdsEnabled != previousSettings.effectiveGeositeAdsEnabled
        if (rulesChanged && _uiState.value.domainInspection != null) {
            clearDomainInspection()
        }
        if (listsChanged || updated.effectiveAllowedDomains != previousSettings.effectiveAllowedDomains) {
            refreshAdBlockCounts()
        }
        val geositeChanged = updated.effectiveGeositeAdsEnabled != previousSettings.effectiveGeositeAdsEnabled
        if (updated.usesAdBlockLists() != previousAdBlockEnabled ||
            ((listsChanged || geositeChanged) && updated.usesAdBlockLists())
        ) {
            val enabled = updated.usesAdBlockLists()
            viewModelScope.launch(Dispatchers.IO) {
                com.opsdeck.app.work.FleetWorkScheduler.scheduleAdBlockRefresh(appContext, enabled)
            }
        }
        if (updated.lowPowerBatteryMode != previousLowPowerBatteryMode && prefs.periodicSyncEnabled) {
            val userInterval = prefs.periodicSyncIntervalMinutes.toLong()
            val wifiOnly = prefs.periodicSyncWifiOnly
            viewModelScope.launch(Dispatchers.IO) {
                com.opsdeck.app.work.FleetWorkScheduler.schedulePeriodicFleetSync(
                    context = appContext,
                    intervalMinutes = userInterval,
                    requireUnmeteredWifi = wifiOnly
                )
            }
        }
        if (!isActiveTunnel) {
            com.opsdeck.app.vpn.VpnQuickSettingsTileService.requestTileSync(appContext)
            com.opsdeck.app.vpn.VpnStatusWidgetProvider.requestWidgetUpdate(appContext)
        }
    }

    fun clearPendingConfigChanges() = VpnImportSignal.clear()

    /** Checks the server that is to connect and saves it as the choice. For [picked] and [isRestart] see VpnTunnelActions.connect. */
    internal fun prepareConnect(profileId: String?, honorSwitchRule: Boolean, picked: Boolean, isRestart: Boolean): ConnectCheck {
        val current = _uiState.value.settings
        val target = current.profiles.find { it.id == profileId } ?: current.activeProfile ?: return ConnectCheck.NoServer
        val mayUseAnother = honorSwitchRule && current.switchRule != VpnServerSwitchRule.MANUAL_STRICT &&
            current.profiles.any { VpnServerSwitchEngine.isSyncedProfile(it) }
        if (!mayUseAnother) {
            // Said before anything is stopped: a running tunnel stays up
            if (XrayConfigBuilder.parseProxyUri(target.vlessUri) == null) return ConnectCheck.NeedsLink(target)
            VpnServerSwitchEngine.unsupportedReason(target)?.let { return ConnectCheck.Unsupported(target, it) }
        }
        val chosen = when {
            isRestart -> current.copy(adBlockOnlyMode = false)
            picked -> current.withPickedServer(target.id)
            else -> current.withChosenServer(target.id)
        }
        if (chosen != current) persistSettings(chosen, markDirtyIfConnected = false)
        clearPendingConfigChanges()
        return ConnectCheck.Ready(target.id, usesAndroidVpn = current.tunnelMode != VpnTunnelMode.PROXY_ONLY)
    }

    fun refreshAdBlockCounts() {
        viewModelScope.launch(Dispatchers.IO) {
            val cur = _uiState.value.settings
            val customIds = cur.customAdBlockListUrls.filter { it.isNotBlank() }.map { AdBlockListManager.customListId(it) }
            val listIds = AdBlockListManager.BUILTIN_LISTS.map { it.id } + customIds
            val stats = listIds.associateWith { id ->
                AdBlockListManager.getCachedDomainStats(appContext, id)
            }
            val downloaded = listIds.filterTo(HashSet()) { AdBlockListManager.cacheFileForListId(appContext, it).exists() }
            val capReached = AdBlockListManager.loadCachedDomainsWithStatus(
                context = appContext,
                enabledListIds = cur.enabledAdBlockListIds,
                customUrls = cur.customAdBlockListUrls,
                customAllowedDomains = cur.effectiveAllowedDomains
            ).capReached
            val failed = AdBlockListAttempts.read(appContext).filterValues { it.failureCount > 0 }.keys
            val geositeCount = GeositeAdsReader.prepareAdsRuntime(appContext, AdBlockListManager.normalizedAllowedSet(cur)).count
            _uiState.update {
                it.copy(
                    cachedCountsByListId = stats.mapValues { (_, pair) -> pair.first },
                    cachedEligibleByListId = stats.mapValues { (_, pair) -> pair.second },
                    failedListIds = failed,
                    downloadedListIds = downloaded,
                    // One that loaded in the meantime has no error any more
                    adBlockListErrors = it.adBlockListErrors.filterKeys { id -> id in failed },
                    adBlockCapReached = capReached,
                    geositeAdsCount = geositeCount
                )
            }
        }
    }

    fun inspectAdBlockDomain(rawInput: String) {
        val currentSettings = _uiState.value.settings
        viewModelScope.launch {
            _uiState.update { it.copy(isInspectingDomain = true) }
            try {
                val result = withContext(Dispatchers.IO) {
                    AdBlockDomainInspector.inspect(appContext, rawInput, currentSettings)
                }
                _uiState.update { it.copy(domainInspection = result) }
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isInspectingDomain = false) }
            }
        }
    }

    fun clearDomainInspection() {
        _uiState.update { it.copy(domainInspection = null) }
    }

    /** Reads the list again each time, so an app installed meanwhile is there. The names of known apps are kept: reading them takes long. */
    fun ensureInstalledAppsLoaded() {
        val current = _uiState.value
        if (current.isLoadingApps || isRefreshingApps) return
        val known = current.installedApps.associateBy { it.packageName }
        isRefreshingApps = true
        viewModelScope.launch {
            if (known.isEmpty()) _uiState.update { it.copy(isLoadingApps = true) }
            try {
                val apps = withContext(Dispatchers.IO) {
                    try {
                        val pm = appContext.packageManager
                        val installedAppsRaw = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
                        } else {
                            @Suppress("DEPRECATION")
                            pm.getInstalledApplications(0)
                        }
                        installedAppsRaw
                            .filter { it.packageName != appContext.packageName }
                            .map { app ->
                                val isSys = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                                known[app.packageName] ?: InstalledAppItem(
                                    packageName = app.packageName,
                                    label = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(app.packageName),
                                    isSystem = isSys
                                )
                            }
                            .sortedBy { it.label.lowercase() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        com.opsdeck.app.model.SafeLog.d("VpnViewModel", "L196: ${e.javaClass.simpleName}")
                        emptyList()
                    }
                }
                if (apps.isNotEmpty() && apps != current.installedApps) _uiState.update { it.copy(installedApps = apps) }
            } finally {
                isRefreshingApps = false
                _uiState.update { it.copy(isLoadingApps = false) }
            }
        }
    }

    fun saveProfile(saved: VpnProfile, isNew: Boolean, markDirtyIfConnected: Boolean = true) {
        val current = _uiState.value.settings
        val updated = if (isNew) {
            current.copy(profiles = current.profiles + saved).withNewServer(saved.id)
        } else {
            current.copy(profiles = current.profiles.map { if (it.id == saved.id) saved else it })
        }
        // A server that was only added changes nothing for the connection
        persistSettings(updated, markDirtyIfConnected = markDirtyIfConnected && !isNew)
    }

    /** Saves the server of the editor; [before] is null for a new one. True when the running connection has to start again for it. */
    internal fun saveEditedServer(before: VpnProfile?, saved: VpnProfile): Boolean {
        if (before == null) {
            saveProfile(saved, isNew = true)
            return false
        }
        val running = OpsDeckVpnService.state.value.takeIf { it.state == VpnConnectionState.CONNECTED || it.state == VpnConnectionState.CONNECTING }
        // Ads only runs without a server
        val isInUse = running?.activeProfileId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY &&
            saved.id == (if (running != null) running.activeProfileId else _uiState.value.settings.activeProfile?.id)
        val connectionChanged = before.cdnAddressOverride.trim() != saved.cdnAddressOverride.trim() ||
            before.cdnPortOverride != saved.cdnPortOverride ||
            before.vlessUri.trim() != saved.vlessUri.trim() ||
            before.routingModeOverride != saved.routingModeOverride ||
            before.adBlockOverride != saved.adBlockOverride
        // A server that cannot connect is refused, and the running connection stays as it is
        val startsAgain = running != null && isInUse && connectionChanged && VpnServerSwitchEngine.isSyncedProfile(saved)
        // "Different routes" may use this server next to the main one; the country decides which route does
        val changesRoute = isRunningServerIn(setOf(saved.id)) &&
            (connectionChanged || VpnServerSwitchEngine.inferCountryCode(before) != VpnServerSwitchEngine.inferCountryCode(saved))
        saveProfile(saved, isNew = false, markDirtyIfConnected = (isInUse || changesRoute) && !startsAgain)
        return startsAgain
    }

    /** Puts [domain] into the link of the REALITY [server] and returns the server that it was changed in. */
    internal fun useSniDomain(server: VpnProfile, domain: String): VpnProfile {
        val latest = _uiState.value.settings.profiles.find { it.id == server.id } ?: server
        val link = RealitySniServerUpdater.replaceSniInUri(latest.vlessUri, domain)
        if (link != null && link != latest.vlessUri) {
            saveProfile(latest.copy(vlessUri = link, lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNTESTED, lastDelayCheckedAtMs = 0L), isNew = false)
        }
        return latest
    }

    /** Chosen at once, but not while another server is in use: that one would then look like a backup of this one. */
    private fun VpnSettings.withNewServer(id: String): VpnSettings {
        val running = OpsDeckVpnService.state.value.takeIf { it.state == VpnConnectionState.CONNECTED || it.state == VpnConnectionState.CONNECTING }?.activeProfileId
        return when {
            // Ads only runs without a server and goes on
            running == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY -> copy(activeProfileId = id)
            running != null && running != id && profiles.any { it.id == running } -> this
            else -> withChosenServer(id)
        }
    }

    fun deleteProfile(profileId: String) {
        val current = _uiState.value.settings
        val remaining = current.profiles.filterNot { it.id == profileId }
        val nextActive = if (current.activeProfileId == profileId) remaining.firstOrNull()?.id else current.activeProfileId
        persistSettings(
            current.copy(profiles = remaining, activeProfileId = nextActive),
            markDirtyIfConnected = isRunningServerIn(setOf(profileId)) && remaining.isNotEmpty()
        )
        if (remaining.isEmpty()) {
            clearPendingConfigChanges()
        }
    }

    fun quickImportVless(rawUri: String): VpnProfile? {
        val imported = VpnSubscriptionImporter.parseSubscriptionPayload(rawUri)
        if (imported.isEmpty()) return null
        val current = _uiState.value.settings
        val merge = VpnSubscriptionImporter.mergeImported(current.profiles, imported)
        val firstKey = VpnSubscriptionImporter.canonicalProfileKey(imported.first().vlessUri)
        // Already imported: select the existing profile instead of adding a duplicate with a new id.
        val target = merge.added.firstOrNull()
            ?: merge.profiles.firstOrNull { VpnSubscriptionImporter.canonicalProfileKey(it.vlessUri) == firstKey }
            ?: return null
        val chosen = current.copy(profiles = merge.profiles).withNewServer(target.id)
        if (chosen != current) persistSettings(chosen, markDirtyIfConnected = isRunningServerIn(merge.updatedIds))
        return target
    }

    /** Returns how many servers were added or got a changed link. */
    fun quickImportBulk(rawInput: String): Int {
        val imported = VpnSubscriptionImporter.parseSubscriptionPayload(rawInput)
        if (imported.isEmpty()) return 0
        val current = _uiState.value.settings
        val merge = VpnSubscriptionImporter.mergeImported(current.profiles, imported)
        if (merge.added.isEmpty() && merge.updatedIds.isEmpty()) return 0
        val saved = current.copy(profiles = merge.profiles)
        persistSettings(
            // The same as in the one-URI import path
            if (merge.added.size == 1) saved.withNewServer(merge.added.first().id)
            else saved.copy(activeProfileId = current.activeProfileId ?: merge.profiles.first().id),
            markDirtyIfConnected = isRunningServerIn(merge.updatedIds)
        )
        return merge.added.size + merge.updatedIds.size
    }

    /** Adds the servers of all links in [text]. When all of them are known, the first one is chosen. */
    internal fun importLinks(text: String): LinkImport {
        val count = quickImportBulk(text)
        if (count > 0) return LinkImport.Imported(count)
        if (VpnSubscriptionImporter.parseSubscriptionPayload(text).isEmpty()) return LinkImport.NoLink
        return quickImportVless(text)?.let { LinkImport.AlreadySaved(it) } ?: LinkImport.AllSaved
    }

    /** The server in use or one that a route uses: the core keeps the old link until the next connection. */
    internal fun isRunningServerIn(ids: Set<String>): Boolean =
        OpsDeckVpnService.state.value.activeProfileId in ids || OpsDeckVpnService.runningRoutes?.serverIds.orEmpty().any { it in ids }

    fun importSubscriptionUrl(
        url: String,
        onComplete: (addedCount: Int, updatedCount: Int, totalFound: Int, error: String?) -> Unit
    ) {
        if (_uiState.value.isImportingSubscription) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingSubscription = true) }
            try {
                val result = VpnSubscriptionImporter.fetchSubscriptionUrl(url)
                result.onSuccess { fetched ->
                    val latest = withContext(Dispatchers.IO) { prefs.loadVpnSettings() }
                    val merge = VpnSubscriptionImporter.mergeImported(latest.profiles, fetched)
                    if (merge.added.isNotEmpty() || merge.updatedIds.isNotEmpty()) {
                        persistSettings(
                            latest.copy(profiles = merge.profiles, activeProfileId = latest.activeProfileId ?: merge.profiles.first().id),
                            markDirtyIfConnected = isRunningServerIn(merge.updatedIds)
                        )
                    }
                    onComplete(merge.added.size, merge.updatedIds.size, fetched.size, null)
                }.onFailure { err ->
                    onComplete(0, 0, 0, err.message ?: "Subscription fetch failed")
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isImportingSubscription = false) }
            }
        }
    }

    fun restoreDefaultFleetServers(): Int {
        val current = _uiState.value.settings
        val builtinById = DEFAULT_FLEET_VPN_PROFILES.associateBy { it.id }
        var restoredCount = 0
        val updatedExisting = current.profiles.map { p ->
            val preset = builtinById[p.id]
            if (preset != null && p.vlessUri.isBlank() && preset.vlessUri.isNotBlank()) {
                restoredCount++
                p.copy(vlessUri = preset.vlessUri, countryCode = p.countryCode.ifBlank { preset.countryCode })
            } else {
                p
            }
        }
        val existingIds = updatedExisting.map { it.id }.toSet()
        val missing = DEFAULT_FLEET_VPN_PROFILES.filter { preset -> preset.id !in existingIds }
        restoredCount += missing.size
        if (restoredCount == 0) return 0
        val merged = updatedExisting + missing
        val nextActive = current.activeProfileId ?: merged.firstOrNull()?.id
        persistSettings(current.copy(profiles = merged, activeProfileId = nextActive), markDirtyIfConnected = false)
        return restoredCount
    }

    fun syncSingleProfile(
        profile: VpnProfile,
        node: FleetNode,
        onComplete: (success: Boolean, message: String) -> Unit
    ) {
        if (profile.id in _uiState.value.syncingProfileIds) return
        viewModelScope.launch {
            _uiState.update { it.copy(syncingProfileIds = it.syncingProfileIds + profile.id) }
            try {
                val res = withContext(Dispatchers.IO) {
                    VlessSshFetcher.fetchLiveVlessUri(node, appContext)
                }
                res.onSuccess { uri ->
                    val latest = withContext(Dispatchers.IO) { prefs.loadVpnSettings() }
                    val linked = latest.profiles.filter { it.id == profile.id || it.nodeHostname.equals(node.hostname, ignoreCase = true) }
                    if (VlessSshFetcher.profileForLink(linked, uri)?.id != profile.id) {
                        onComplete(false, "${node.hostname} gives the link of another server of yours, so ${profile.name} was not changed")
                        return@onSuccess
                    }
                    val updatedProfiles = latest.profiles.map {
                        if (it.id == profile.id && it.vlessUri != uri) {
                            it.copy(
                                vlessUri = uri,
                                lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNTESTED,
                                lastDelayCheckedAtMs = 0L
                            )
                        } else if (it.id == profile.id) {
                            it.copy(vlessUri = uri)
                        } else {
                            it
                        }
                    }
                    persistSettings(
                        latest.copy(profiles = updatedProfiles),
                        markDirtyIfConnected = updatedProfiles != latest.profiles && isRunningServerIn(setOf(profile.id))
                    )
                    onComplete(true, "Synced ${profile.name} via SSH")
                }.onFailure { err ->
                    onComplete(false, "SSH sync failed for ${node.hostname}: ${err.message ?: "unreachable"}")
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(syncingProfileIds = it.syncingProfileIds - profile.id) }
            }
        }
    }

    /** Updates the servers that belong to a node and adds the ones that run on the other [nodes]. */
    internal fun syncServersFromNodes(
        nodes: List<FleetNode>,
        onComplete: (NodeSyncResult) -> Unit
    ) {
        if (_uiState.value.isSyncingAll) return
        val nodesByHost = nodes.associateBy { it.hostname.lowercase() }
        val targets = _uiState.value.settings.profiles.mapNotNull { profile ->
            val node = profile.nodeHostname.takeIf { it.isNotBlank() }?.let { nodesByHost[it.lowercase()] }
            if (node != null) profile to node else null
        }
        val linkedHosts = targets.map { (_, node) -> node.hostname.lowercase() }.toSet()
        val otherNodes = nodes.filter { it.hostname.lowercase() !in linkedHosts }
        if (nodes.isEmpty()) {
            onComplete(NodeSyncResult())
            return
        }
        val targetIds = targets.map { it.first.id }.toSet()
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingAll = true, syncingProfileIds = it.syncingProfileIds + targetIds) }
            try {
                val profilesByNode = targets.groupBy({ it.second }, { it.first })
                val (linkedAnswers, otherAnswers) = withContext(Dispatchers.IO) {
                    coroutineScope {
                        val linked = profilesByNode.map { (node, profiles) ->
                            async { VlessSshFetcher.fetchLiveVlessUri(node, appContext).mapCatching { uri -> serverIdForLink(node, profiles, uri) to uri } }
                        }
                        val others = otherNodes.map { node ->
                            async { VlessSshFetcher.fetchLiveVlessUri(node, appContext).map { node.hostname to it } }
                        }
                        linked.awaitAll() to others.awaitAll()
                    }
                }
                val fetchedById = linkedAnswers.mapNotNull { it.getOrNull() }.toMap()
                val foundByHost = otherAnswers.mapNotNull { it.getOrNull() }.toMap()
                // Most nodes run no VPN server, which is no failure unless one of the servers belongs to the node
                val errors = linkedAnswers.mapNotNull { it.exceptionOrNull() } +
                    otherAnswers.mapNotNull { it.exceptionOrNull() }.filterNot { it is NoVpnServerOnNodeException }
                var addedCount = 0
                if (fetchedById.isNotEmpty() || foundByHost.isNotEmpty()) {
                    val latest = withContext(Dispatchers.IO) { prefs.loadVpnSettings() }
                    val updatedProfiles = latest.profiles.map { p ->
                        val newUri = fetchedById[p.id]
                        if (newUri != null && newUri != p.vlessUri) {
                            p.copy(
                                vlessUri = newUri,
                                lastRealDelayMs = VpnServerSwitchEngine.DELAY_UNTESTED,
                                lastDelayCheckedAtMs = 0L
                            )
                        } else if (newUri != null) {
                            p.copy(vlessUri = newUri)
                        } else {
                            p
                        }
                    }
                    val saved = latest.copy(profiles = updatedProfiles).withNodeServers(foundByHost)
                    addedCount = saved.profiles.size - latest.profiles.size
                    if (saved != latest) persistSettings(saved, markDirtyIfConnected = isRunningServerIn((saved.profiles - latest.profiles.toSet()).map { it.id }.toSet()))
                }
                onComplete(
                    NodeSyncResult(
                        updated = fetchedById.size,
                        linked = profilesByNode.size,
                        added = addedCount,
                        known = (foundByHost.size - addedCount).coerceAtLeast(0),
                        failed = errors.size,
                        firstError = errors.firstOrNull()?.message.orEmpty()
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isSyncingAll = false, syncingProfileIds = it.syncingProfileIds - targetIds) }
            }
        }
    }

    private fun serverIdForLink(node: FleetNode, linked: List<VpnProfile>, uri: String): String =
        VlessSshFetcher.profileForLink(linked, uri)?.id ?: throw IllegalStateException("${node.hostname} gives the link of another server of yours")

    fun updateAdBlockLists(onComplete: (okCount: Int, totalLists: Int, totalDomains: Int) -> Unit) {
        if (_uiState.value.isUpdatingLists) return
        val current = _uiState.value.settings
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingLists = true) }
            try {
                val summary = withContext(Dispatchers.IO) {
                    AdBlockListManager.updateEnabledLists(
                        context = appContext,
                        enabledListIds = current.enabledAdBlockListIds,
                        customUrls = current.customAdBlockListUrls,
                        excludeGeositeAds = current.effectiveGeositeAdsEnabled
                    )
                }
                val outcome = AdBlockListManager.evaluateManualUpdateOutcome(summary.results)
                val errMap = summary.results.filter { !it.success && it.error.isNotBlank() }.associate { it.listId to it.error }
                _uiState.update { it.copy(adBlockListErrors = errMap) }
                if (outcome.shouldMarkFresh) {
                    persistSettings(_uiState.value.settings.copy(adBlockLastUpdatedMs = summary.updatedAtMs))
                }
                refreshAdBlockCounts()
                onComplete(outcome.okCount, outcome.totalCount, summary.totalUniqueDomains)
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isUpdatingLists = false) }
            }
        }
    }

    fun probeAllServersRealDelay(
        applyRuleIfConnected: Boolean = true,
        onComplete: (reachableCount: Int, totalSynced: Int, decision: VpnServerSwitchEngine.SwitchDecision?) -> Unit
    ) {
        if (_uiState.value.isProbingDelays) return
        viewModelScope.launch {
            _uiState.update { it.copy(isProbingDelays = true) }
            try {
                val latest = withContext(Dispatchers.IO) { prefs.loadVpnSettings() }
                val synced = latest.profiles.filter { VpnServerSwitchEngine.isSyncedProfile(it) }
                if (synced.isEmpty()) {
                    onComplete(0, 0, null)
                    return@launch
                }
                val connectedActiveId = if (OpsDeckVpnService.state.value.state == VpnConnectionState.CONNECTED) {
                    OpsDeckVpnService.state.value.activeProfileId
                } else null
                val measured = withContext(Dispatchers.IO) {
                    val networks = phoneNetworks(appContext)
                    XrayCoreBridge.initCoreEnv(appContext.filesDir.absolutePath)
                    VpnServerSwitchEngine.probeProfilesRealDelay(
                        profiles = synced,
                        testUrl = latest.probeTestUrl,
                        activeConnectedProfileId = connectedActiveId
                    ).let { all -> if (phoneNetworks(appContext) == networks) all else all.filterValues { it > 0L } }
                }
                val now = System.currentTimeMillis()
                // Without internet no server answers, which says nothing about the servers
                val results = if (measured.values.none { it > 0L } && !hasInternet(appContext)) emptyMap() else measured
                if (results.isNotEmpty()) VpnLatencyHistoryStore.recordBatch(appContext, results, now)
                val isConnected = OpsDeckVpnService.state.value.state == VpnConnectionState.CONNECTED
                // Block Ad Only is not a proxy server: measuring delays must never replace it with a proxy tunnel
                val runningAdBlockOnly = isConnected &&
                    OpsDeckVpnService.state.value.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
                val runningId = if (isConnected) OpsDeckVpnService.state.value.activeProfileId else null
                // Decided and saved in one step on the settings as they are now: the test can take a minute, and a server
                // or rule the user picked meanwhile must win.
                val (saved, decision) = withContext(Dispatchers.IO) {
                    val experience = ServerMemory.experience(appContext, now)
                    var made: VpnServerSwitchEngine.SwitchDecision? = null
                    val stored = prefs.updateVpnSettings { cur ->
                        val withDelays = cur.copy(
                            profiles = cur.profiles.map { p ->
                                results[p.id]?.let { d -> p.copy(lastRealDelayMs = d, lastDelayCheckedAtMs = now) } ?: p
                            }
                        )
                        val d = VpnServerSwitchEngine.evaluateSwitchRule(
                            settings = withDelays,
                            currentProfileId = runningId ?: cur.activeProfileId,
                            measuredDelaysMs = measured,
                            liveTunnelActive = isConnected && !runningAdBlockOnly,
                            experience = experience
                        )
                        made = d
                        val target = d.targetProfile
                        // Manual + Failover keeps the user's own choice selected; a backup is used only while connected
                        if (!runningAdBlockOnly && d.shouldSwitch && target != null && cur.switchRule != VpnServerSwitchRule.MANUAL_FAILOVER) {
                            withDelays.copy(activeProfileId = target.id)
                        } else withDelays
                    }
                    stored to checkNotNull(made)
                }
                val activeId = runningId ?: saved.activeProfileId
                _uiState.update { it.copy(settings = saved) }
                val moves = applyRuleIfConnected && isConnected && !runningAdBlockOnly && decision.shouldSwitch && decision.targetProfile != null && decision.targetProfile.id != activeId
                if (moves && decision.targetProfile != null) {
                    OpsDeckVpnService.startVpn(appContext, decision.targetProfile.id, honorSwitchRule = false)
                }
                val reachable = measured.values.count { it > 0L }
                onComplete(reachable, synced.size, switchThatHappened(decision, saved.switchRule, runningAdBlockOnly, moves))
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isProbingDelays = false) }
            }
        }
    }
}

/**
 * What a speed test really changed, for the message after it: a running VPN that moves ([hasMoved]) or a saved choice. With
 * Manual + Failover a backup is neither chosen nor used while the VPN is off.
 */
internal fun switchThatHappened(
    decision: VpnServerSwitchEngine.SwitchDecision,
    rule: VpnServerSwitchRule,
    isAdsOnlyRunning: Boolean,
    hasMoved: Boolean
): VpnServerSwitchEngine.SwitchDecision? =
    decision.takeIf { hasMoved || (!isAdsOnlyRunning && it.shouldSwitch && rule != VpnServerSwitchRule.MANUAL_FAILOVER) }
