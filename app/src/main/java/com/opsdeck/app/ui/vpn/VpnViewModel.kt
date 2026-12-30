package com.opsdeck.app.ui.vpn

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.vpn.AdBlockDomainInspection
import com.opsdeck.app.vpn.AdBlockDomainInspector
import com.opsdeck.app.vpn.AdBlockListAttempts
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.GeositeAdsReader
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.ServerMemory
import com.opsdeck.app.vpn.VlessSshFetcher
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnLatencyHistoryStore
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSubscriptionImporter
import com.opsdeck.app.vpn.XrayCoreBridge
import com.opsdeck.app.vpn.withNodeServers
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
    val adBlockCapReached: Boolean = false,
    val geositeAdsCount: Int = 0,
    val domainInspection: AdBlockDomainInspection? = null,
    val isInspectingDomain: Boolean = false
)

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
                if (snapshot.state == VpnConnectionState.DISCONNECTED || snapshot.state == VpnConnectionState.ERROR) {
                    _uiState.update { it.copy(hasPendingConfigChanges = false) }
                }
            }
        }
        viewModelScope.launch {
            com.opsdeck.app.config.VpnImportSignal.changedDuringSession.collect { sessionId ->
                val vpn = OpsDeckVpnService.state.value
                if (sessionId > 0L && vpn.state == VpnConnectionState.CONNECTED && vpn.sessionId == sessionId) {
                    _uiState.update { it.copy(hasPendingConfigChanges = true) }
                }
            }
        }
        viewModelScope.launch {
            com.opsdeck.app.work.FleetWorkScheduler
                .observeAdBlockRefreshTimestamp(appContext)
                .collect {
                    val fresh = withContext(Dispatchers.IO) { prefs.loadVpnSettings() }
                    val listsRefreshed = fresh.adBlockLastUpdatedMs != _uiState.value.settings.adBlockLastUpdatedMs
                    val tunnelUp = OpsDeckVpnService.state.value.state == VpnConnectionState.CONNECTED
                    // New list contents only reach a running tunnel on reconnect: offer "Apply & Reconnect".
                    _uiState.update { it.copy(settings = fresh, hasPendingConfigChanges = it.hasPendingConfigChanges || (listsRefreshed && tunnelUp && fresh.usesAdBlockLists())) }
                    refreshAdBlockCounts()
                }
        }
        VpnLatencyHistoryStore.init(appContext)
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
        _uiState.update {
            it.copy(
                settings = updated,
                hasPendingConfigChanges = it.hasPendingConfigChanges || dirty
            )
        }
        // Synchronous: saveVpnSettings updates the in-memory cache and uses SharedPreferences.apply(),
        // so writes stay ordered and the service never reads a stale snapshot.
        prefs.saveVpnSettings(updated)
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

    fun clearPendingConfigChanges() {
        _uiState.update { it.copy(hasPendingConfigChanges = false) }
    }

    fun refreshAdBlockCounts() {
        viewModelScope.launch(Dispatchers.IO) {
            val cur = _uiState.value.settings
            val customIds = cur.customAdBlockListUrls.filter { it.isNotBlank() }.map { AdBlockListManager.customListId(it) }
            val stats = (AdBlockListManager.BUILTIN_LISTS.map { it.id } + customIds).associateWith { id ->
                AdBlockListManager.getCachedDomainStats(appContext, id)
            }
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

    fun ensureInstalledAppsLoaded() {
        val current = _uiState.value
        if (current.installedApps.isNotEmpty() || current.isLoadingApps) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingApps = true) }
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
                                InstalledAppItem(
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
                _uiState.update { it.copy(installedApps = apps) }
            } finally {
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
        persistSettings(updated, markDirtyIfConnected = markDirtyIfConnected && !(isNew && updated.activeProfileId == current.activeProfileId))
    }

    /** Chosen at once, but not while another server is in use: that one would then look like a backup of this one. */
    private fun VpnSettings.withNewServer(id: String): VpnSettings {
        val running = OpsDeckVpnService.state.value.takeIf { it.state == VpnConnectionState.CONNECTED || it.state == VpnConnectionState.CONNECTING }?.activeProfileId
        return if (running != null && running != id && profiles.any { it.id == running }) this else withChosenServer(id)
    }

    fun deleteProfile(profileId: String) {
        val current = _uiState.value.settings
        val remaining = current.profiles.filterNot { it.id == profileId }
        val nextActive = if (current.activeProfileId == profileId) remaining.firstOrNull()?.id else current.activeProfileId
        val wasActive = current.activeProfileId == profileId
        persistSettings(
            current.copy(profiles = remaining, activeProfileId = nextActive),
            markDirtyIfConnected = wasActive && remaining.isNotEmpty()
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
        if (chosen != current) persistSettings(chosen)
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

    /** The server in use or one that a route uses: the core keeps the old link until the next connection. */
    private fun isRunningServerIn(ids: Set<String>): Boolean =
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
                    persistSettings(latest.copy(profiles = updatedProfiles))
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
    fun syncServersFromNodes(
        nodes: List<FleetNode>,
        onComplete: (okCount: Int, totalCount: Int, addedCount: Int) -> Unit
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
            onComplete(0, 0, 0)
            return
        }
        val targetIds = targets.map { it.first.id }.toSet()
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingAll = true, syncingProfileIds = it.syncingProfileIds + targetIds) }
            try {
                val profilesByNode = targets.groupBy({ it.second }, { it.first })
                val (fetchedById, foundByHost) = withContext(Dispatchers.IO) {
                    coroutineScope {
                        val linked = profilesByNode.map { (node, profiles) ->
                            async {
                                VlessSshFetcher.fetchLiveVlessUri(node, appContext).getOrNull()
                                    ?.let { uri -> VlessSshFetcher.profileForLink(profiles, uri)?.let { it.id to uri } }
                            }
                        }
                        val others = otherNodes.map { node ->
                            async { VlessSshFetcher.fetchLiveVlessUri(node, appContext).getOrNull()?.let { node.hostname to it } }
                        }
                        linked.awaitAll().filterNotNull().toMap() to others.awaitAll().filterNotNull().toMap()
                    }
                }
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
                onComplete(fetchedById.size, profilesByNode.size, addedCount)
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isSyncingAll = false, syncingProfileIds = it.syncingProfileIds - targetIds) }
            }
        }
    }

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

    /** The phone's own connection, without the VPN on top of it. */
    private fun hasInternet(): Boolean = runCatching {
        val cm = appContext.getSystemService(android.net.ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }.any {
            it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }.getOrDefault(true)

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
                    XrayCoreBridge.initCoreEnv(appContext.filesDir.absolutePath)
                    VpnServerSwitchEngine.probeProfilesRealDelay(
                        profiles = synced,
                        testUrl = latest.probeTestUrl,
                        activeConnectedProfileId = connectedActiveId
                    )
                }
                val now = System.currentTimeMillis()
                // Without internet no server answers, which says nothing about the servers
                val results = if (measured.values.none { it > 0L } && !hasInternet()) emptyMap() else measured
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
                        if (!runningAdBlockOnly && d.shouldSwitch && target != null && cur.switchRule != com.opsdeck.app.vpn.VpnServerSwitchRule.MANUAL_FAILOVER) {
                            withDelays.copy(activeProfileId = target.id)
                        } else withDelays
                    }
                    stored to checkNotNull(made)
                }
                val activeId = runningId ?: saved.activeProfileId
                _uiState.update { it.copy(settings = saved) }
                if (applyRuleIfConnected && isConnected && !runningAdBlockOnly && decision.shouldSwitch && decision.targetProfile != null && decision.targetProfile.id != activeId) {
                    OpsDeckVpnService.startVpn(appContext, decision.targetProfile.id, honorSwitchRule = false)
                }
                val reachable = measured.values.count { it > 0L }
                onComplete(reachable, synced.size, decision)
            } catch (e: CancellationException) {
                throw e
            } finally {
                _uiState.update { it.copy(isProbingDelays = false) }
            }
        }
    }
}
