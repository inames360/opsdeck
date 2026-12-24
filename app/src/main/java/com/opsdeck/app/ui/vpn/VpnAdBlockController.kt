package com.opsdeck.app.ui.vpn

import android.content.Context
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnRuntimeSnapshot

/**
 * Holds transient input-field state and action callbacks for the AdBlock tab,
 * keeping [com.opsdeck.app.ui.components.VpnTunnelSheet] comfortably below its line ceiling.
 */
class VpnAdBlockController {
    var customListUrlInput by mutableStateOf("")
    var customDomainInput by mutableStateOf("")
    var customAllowedDomainInput by mutableStateOf("")
    var domainCheckInput by mutableStateOf("")
}

fun LazyListScope.vpnAdBlockSectionFromController(
    uiState: VpnUiState,
    runtime: VpnRuntimeSnapshot,
    enabledAdBlockSet: Set<String>,
    controller: VpnAdBlockController,
    vpnViewModel: VpnViewModel,
    context: Context,
    messenger: AppMessenger?,
    onToggleBlockAdOnly: (Boolean) -> Unit,
    onOpenPerAppTab: () -> Unit
) {
    val settings = uiState.settings
    vpnAdBlockSectionItems(
        settings = settings,
        enabledAdBlockSet = enabledAdBlockSet,
        cachedCountsByListId = uiState.cachedCountsByListId,
        cachedEligibleByListId = uiState.cachedEligibleByListId,
        listErrorsById = uiState.adBlockListErrors,
        adBlockCapReached = uiState.adBlockCapReached,
        geositeAdsCount = uiState.geositeAdsCount,
        domainCheckInput = controller.domainCheckInput,
        onDomainCheckInputChange = {
            controller.domainCheckInput = it
            if (uiState.domainInspection != null) vpnViewModel.clearDomainInspection()
        },
        domainInspection = uiState.domainInspection,
        isInspectingDomain = uiState.isInspectingDomain,
        onCheckDomainClick = { vpnViewModel.inspectAdBlockDomain(controller.domainCheckInput) },
        onQuickAllowDomain = { domain ->
            vpnViewModel.persistSettings(
                settings.copy(
                    customAllowedDomains = (settings.customAllowedDomains + domain).distinct(),
                    customBlockedDomains = settings.customBlockedDomains - domain
                )
            )
            messenger.notify(context, "Allowlisted $domain", FeedbackLevel.SUCCESS)
        },
        onQuickBlockDomain = { domain ->
            vpnViewModel.persistSettings(
                settings.copy(
                    customBlockedDomains = (settings.customBlockedDomains + domain).distinct(),
                    customAllowedDomains = settings.customAllowedDomains - domain
                )
            )
            messenger.notify(context, "Blocked $domain", FeedbackLevel.SUCCESS)
        },
        isUpdatingLists = uiState.isUpdatingLists,
        customListUrlInput = controller.customListUrlInput,
        onCustomListUrlInputChange = { controller.customListUrlInput = it },
        customDomainInput = controller.customDomainInput,
        onCustomDomainInputChange = { controller.customDomainInput = it },
        customAllowedDomainInput = controller.customAllowedDomainInput,
        onCustomAllowedDomainInputChange = { controller.customAllowedDomainInput = it },
        isAdBlockOnlyRunning = (runtime.state == VpnConnectionState.CONNECTED || runtime.state == VpnConnectionState.CONNECTING) &&
            runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY,
        onToggleBlockAdOnly = onToggleBlockAdOnly,
        onToggleBlockAdOnlyAllApps = { vpnViewModel.persistSettings(settings.copy(adBlockOnlyAllApps = it)) },
        onToggleAdBlock = { vpnViewModel.persistSettings(settings.copy(adBlockEnabled = it)) },
        onToggleAdBlockDns = { vpnViewModel.persistSettings(settings.copy(useAdBlockDns = it)) },
        onToggleStrictDnsGuard = { vpnViewModel.persistSettings(settings.copy(strictAdBlockDnsGuard = it)) },
        onToggleKeepPushServices = { vpnViewModel.persistSettings(settings.copy(keepPushServices = it)) },
        onToggleAutoApplyRefresh = { vpnViewModel.persistSettings(settings.copy(adBlockAutoApplyRefresh = it)) },
        onToggleGeositeAds = { vpnViewModel.persistSettings(settings.copy(geositeAdsEnabled = it)) },
        onUpdateListsClick = {
            vpnViewModel.updateAdBlockLists { okCount, totalLists, totalDomains ->
                val msg = if (okCount == 0 && totalLists > 0) {
                    "Failed to update remote lists (0/$totalLists) — keeping cached domains"
                } else {
                    "Updated $okCount/$totalLists lists ($totalDomains domains cached)"
                }
                messenger.notify(context, msg, if (okCount == totalLists && totalLists > 0) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
            }
        },
        onToggleBuiltinList = { listId, checked ->
            val updated = if (checked) (settings.enabledAdBlockListIds + listId).distinct() else settings.enabledAdBlockListIds - listId
            vpnViewModel.persistSettings(settings.copy(enabledAdBlockListIds = updated))
        },
        onAddCustomListUrl = {
            val clean = controller.customListUrlInput.trim()
            if (clean.startsWith("http://") || clean.startsWith("https://")) {
                vpnViewModel.persistSettings(settings.copy(customAdBlockListUrls = (settings.customAdBlockListUrls + clean).distinct()))
                controller.customListUrlInput = ""
            }
        },
        onRemoveCustomListUrl = { url ->
            vpnViewModel.persistSettings(settings.copy(customAdBlockListUrls = settings.customAdBlockListUrls - url))
        },
        onAddCustomDomain = {
            val clean = AdBlockListManager.normalizeCustomDomain(controller.customDomainInput)
            if (clean != null) {
                vpnViewModel.persistSettings(
                    settings.copy(
                        customBlockedDomains = (settings.customBlockedDomains + clean).distinct(),
                        customAllowedDomains = settings.customAllowedDomains - clean
                    )
                )
                controller.customDomainInput = ""
            }
        },
        onRemoveCustomDomain = { domain ->
            vpnViewModel.persistSettings(settings.copy(customBlockedDomains = settings.customBlockedDomains - domain))
        },
        onAddCustomAllowedDomain = {
            val clean = AdBlockListManager.normalizeCustomDomain(controller.customAllowedDomainInput)
            if (clean != null) {
                vpnViewModel.persistSettings(
                    settings.copy(
                        customAllowedDomains = (settings.customAllowedDomains + clean).distinct(),
                        customBlockedDomains = settings.customBlockedDomains - clean
                    )
                )
                controller.customAllowedDomainInput = ""
            }
        },
        onRemoveCustomAllowedDomain = { domain ->
            vpnViewModel.persistSettings(settings.copy(customAllowedDomains = settings.customAllowedDomains - domain))
        },
        onSwitchPerAppToAllApps = {
            vpnViewModel.persistSettings(settings.copy(perAppMode = PerAppProxyMode.ALL_APPS))
            messenger.notify(context, "Per-App Proxy set to All Apps", FeedbackLevel.INFO)
        },
        onOpenPerAppTab = onOpenPerAppTab
    )
}
