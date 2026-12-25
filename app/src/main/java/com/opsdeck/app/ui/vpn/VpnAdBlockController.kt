package com.opsdeck.app.ui.vpn

import com.opsdeck.app.R
import android.content.Context
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.BlockedSiteRecorder
import com.opsdeck.app.vpn.BlockedSiteRecording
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
    onOpenPerAppTab: () -> Unit,
    onApplyNow: () -> Unit = {},
    recording: BlockedSiteRecording = BlockedSiteRecording()
) {
    val settings = uiState.settings
    val isTunnelActive = runtime.state == VpnConnectionState.CONNECTED || runtime.state == VpnConnectionState.CONNECTING

    /** A running tunnel keeps its old rules until it restarts, so offer that right in the message. */
    fun notifyRuleSaved(message: String) {
        if (messenger != null && isTunnelActive) {
            messenger.show(context.getString(R.string.adb_saved_reconnect, message), FeedbackLevel.SUCCESS, actionLabel = context.getString(R.string.adb_apply_now), onAction = onApplyNow)
        } else {
            messenger.notify(context, message, FeedbackLevel.SUCCESS)
        }
    }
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
            notifyRuleSaved(context.getString(R.string.adb_msg_allowed, domain))
        },
        onQuickBlockDomain = { domain ->
            vpnViewModel.persistSettings(
                settings.copy(
                    customBlockedDomains = (settings.customBlockedDomains + domain).distinct(),
                    customAllowedDomains = settings.customAllowedDomains - domain
                )
            )
            notifyRuleSaved(context.getString(R.string.adb_msg_blocked, domain))
        },
        isUpdatingLists = uiState.isUpdatingLists,
        customListUrlInput = controller.customListUrlInput,
        onCustomListUrlInputChange = { controller.customListUrlInput = it },
        customDomainInput = controller.customDomainInput,
        onCustomDomainInputChange = { controller.customDomainInput = it },
        customAllowedDomainInput = controller.customAllowedDomainInput,
        onCustomAllowedDomainInputChange = { controller.customAllowedDomainInput = it },
        isAdBlockOnlyRunning = isTunnelActive &&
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
                    context.getString(R.string.adb_update_failed, totalLists)
                } else {
                    context.getString(R.string.adb_updated, okCount, totalLists, totalDomains)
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
                notifyRuleSaved(context.getString(R.string.adb_msg_blocked, clean))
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
                notifyRuleSaved(context.getString(R.string.adb_msg_allowed, clean))
            }
        },
        onRemoveCustomAllowedDomain = { domain ->
            vpnViewModel.persistSettings(settings.copy(customAllowedDomains = settings.customAllowedDomains - domain))
        },
        onSwitchPerAppToAllApps = {
            vpnViewModel.persistSettings(settings.copy(perAppMode = PerAppProxyMode.ALL_APPS))
            messenger.notify(context, context.getString(R.string.adb_msg_all_apps), FeedbackLevel.INFO)
        },
        onOpenPerAppTab = onOpenPerAppTab,
        recording = recording,
        canRecordBlocked = runtime.state == VpnConnectionState.CONNECTED && runtime.adBlockEnabled,
        onStartRecording = {
            // The restart also applies saved rules
            vpnViewModel.clearPendingConfigChanges()
            BlockedSiteRecorder.start(context)
        },
        onStopRecording = {
            vpnViewModel.clearPendingConfigChanges()
            BlockedSiteRecorder.stop(context)
        }
    )
}
