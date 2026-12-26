package com.opsdeck.app.ui.vpn

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.BlockedSiteRecorder
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.withPerAppMode
import com.opsdeck.app.vpn.VpnSettings

/** Text typed into the pages about ad blocking. */
@Stable
internal class VpnAdBlockInputs {
    var listUrl by mutableStateOf("")
    var ownSite by mutableStateOf("")
    var checkedSite by mutableStateOf("")
}

/** Everything the three pages about ad blocking can do. */
internal class VpnAdBlockActions(
    private val settings: VpnSettings,
    private val inputs: VpnAdBlockInputs,
    private val vpnViewModel: VpnViewModel,
    private val context: Context,
    private val messenger: AppMessenger?,
    private val isTunnelActive: Boolean,
    private val onApplyNow: () -> Unit
) {
    fun change(updated: VpnSettings) = vpnViewModel.persistSettings(updated)

    fun toggleList(listId: String, on: Boolean) =
        change(settings.copy(enabledAdBlockListIds = if (on) (settings.enabledAdBlockListIds + listId).distinct() else settings.enabledAdBlockListIds - listId))

    fun updateLists() = vpnViewModel.updateAdBlockLists { ok, total, domains ->
        val message = if (ok == 0 && total > 0) context.getString(R.string.adb_update_failed, total) else context.getString(R.string.adb_updated, ok, total, domains)
        messenger.notify(context, message, if (ok == total && total > 0) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
    }

    fun addListUrl() {
        val url = inputs.listUrl.trim()
        if (!AdBlockListManager.isValidRemoteListUrl(url)) return
        change(settings.copy(customAdBlockListUrls = (settings.customAdBlockListUrls + url).distinct()))
        inputs.listUrl = ""
    }

    fun removeListUrl(url: String) = change(settings.copy(customAdBlockListUrls = settings.customAdBlockListUrls - url))

    fun typeCheckedSite(text: String) {
        inputs.checkedSite = text
        if (vpnViewModel.uiState.value.domainInspection != null) vpnViewModel.clearDomainInspection()
    }

    fun checkSite() = vpnViewModel.inspectAdBlockDomain(inputs.checkedSite)

    fun allow(site: String) {
        change(settings.copy(customAllowedDomains = (settings.customAllowedDomains + site).distinct(), customBlockedDomains = settings.customBlockedDomains - site))
        notifySaved(context.getString(R.string.adb_msg_allowed, site))
    }

    fun block(site: String) {
        change(settings.copy(customBlockedDomains = (settings.customBlockedDomains + site).distinct(), customAllowedDomains = settings.customAllowedDomains - site))
        notifySaved(context.getString(R.string.adb_msg_blocked, site))
    }

    /** Allows or blocks the site in the field of "Your sites". */
    fun addOwnSite(allow: Boolean) {
        val site = AdBlockListManager.normalizeCustomDomain(inputs.ownSite) ?: return
        if (allow) allow(site) else block(site)
        inputs.ownSite = ""
    }

    fun removeOwnSite(site: String) =
        change(settings.copy(customAllowedDomains = settings.customAllowedDomains - site, customBlockedDomains = settings.customBlockedDomains - site))

    fun useAllApps() {
        change(settings.withPerAppMode(PerAppProxyMode.ALL_APPS))
        messenger.notify(context, context.getString(R.string.adb_msg_all_apps), FeedbackLevel.INFO)
    }

    fun setRecording(on: Boolean) {
        // The restart also applies saved rules
        vpnViewModel.clearPendingConfigChanges()
        if (on) BlockedSiteRecorder.start(context) else BlockedSiteRecorder.stop(context)
    }

    /** A running tunnel keeps its old rules until it restarts, so offer that right in the message. */
    private fun notifySaved(message: String) {
        if (messenger != null && isTunnelActive) {
            messenger.show(
                context.getString(R.string.adb_saved_reconnect, message), FeedbackLevel.SUCCESS,
                actionLabel = context.getString(R.string.adb_apply_now), onAction = onApplyNow
            )
        } else {
            messenger.notify(context, message, FeedbackLevel.SUCCESS)
        }
    }
}
