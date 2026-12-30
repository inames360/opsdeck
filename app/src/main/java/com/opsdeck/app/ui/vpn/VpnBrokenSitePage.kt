package com.opsdeck.app.ui.vpn

import com.opsdeck.app.ui.components.SettingsGroup
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.AdBlockDomainInspection
import com.opsdeck.app.vpn.AdBlockDomainInspector
import com.opsdeck.app.vpn.AdBlockDomainVerdict
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.VpnProfile

/** Find what broke a site, allow it in one tap, and manage the sites the user allowed or blocked. */
internal fun LazyListScope.vpnBrokenSitePageItems(
    uiState: VpnUiState,
    inputs: VpnAdBlockInputs,
    isBlocking: Boolean,
    adServer: VpnProfile?,
    start: AdBlockStart?,
    actions: VpnAdBlockActions
) {
    val settings = uiState.settings
    item(key = "site_blocked") { VpnBlockedSitesCard(settings, isBlocking, adServer, start, onAllow = actions::allow) }
    item(key = "site_check") {
        AppCard {
            CardTitle(stringResource(R.string.adb_test_domain), stringResource(R.string.adb_test_hint))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SiteField(inputs.checkedSite, actions::typeCheckedSite, Modifier.weight(1f))
                OutlinedButton(
                    onClick = actions::checkSite,
                    enabled = !uiState.isInspectingDomain && AdBlockListManager.normalizeCustomDomain(inputs.checkedSite) != null
                ) {
                    if (uiState.isInspectingDomain) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.adb_check))
                }
            }
            uiState.domainInspection?.takeIf { it.verdict != AdBlockDomainVerdict.INVALID }?.let { InspectionResult(it, actions::allow, actions::block) }
        }
    }
    item(key = "site_own") {
        SettingsGroup(stringResource(R.string.adb_own_sites)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                SiteField(inputs.ownSite, { inputs.ownSite = it }, Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val isValid = AdBlockListManager.normalizeCustomDomain(inputs.ownSite) != null
                    OutlinedButton(onClick = { actions.addOwnSite(allow = true) }, enabled = isValid, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.adb_allow_always))
                    }
                    OutlinedButton(onClick = { actions.addOwnSite(allow = false) }, enabled = isValid, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.adb_block_always))
                    }
                }
            }
            val sites = settings.customAllowedDomains.map { it to true } + settings.customBlockedDomains.map { it to false }
            sites.forEach { (site, isAllowed) ->
                key(site, isAllowed) {
                    RemovableRow(
                        title = site,
                        hint = stringResource(if (isAllowed) R.string.adb_allowed_always else R.string.adb_blocked_always),
                        hintColor = if (isAllowed) AppColors.success else AppColors.textSecondary,
                        removeLabel = stringResource(R.string.adb_remove_site, site),
                        onRemove = { actions.removeOwnSite(site) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CardTitle(title: String, hint: String) {
    Column(Modifier.padding(bottom = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
    }
}

@Composable
private fun SiteField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        singleLine = true,
        placeholder = { Text("example.com") },
        isError = value.isNotBlank() && AdBlockListManager.normalizeCustomDomain(value) == null
    )
}

/** The name that a list or switch has on the pages, for a fixed name of [AdBlockDomainInspector]. */
@StringRes
internal fun sourceNameRes(source: String): Int? = when (source) {
    AdBlockDomainInspector.SOURCE_OWN_SITES -> R.string.adb_own_sites
    AdBlockDomainInspector.SOURCE_DNS_GUARD -> R.string.adb_strict_title
    AdBlockDomainInspector.SOURCE_GEOSITE -> R.string.adb_geosite
    AdBlockDomainInspector.SOURCE_GLOBAL -> R.string.adb_global_title
    AdBlockDomainInspector.SOURCE_CN -> R.string.adb_cn_title
    AdBlockDomainInspector.REASON_SMS -> R.string.adb_src_sms
    AdBlockDomainInspector.REASON_NUMBER -> R.string.adb_src_number
    AdBlockDomainInspector.REASON_EMAIL -> R.string.adb_src_email
    AdBlockDomainInspector.REASON_EXCEPTION -> R.string.adb_src_exception
    AdBlockDomainInspector.AD_DNS_NOTE -> R.string.adb_src_dns
    else -> null
}

/** Downloaded lists keep their own names. */
@Composable
private fun sourceName(source: String): String {
    val nameRes = sourceNameRes(source)
    return when {
        nameRes != null -> stringResource(nameRes)
        source.startsWith("In ") && source.endsWith(AdBlockDomainInspector.OVER_LIMIT_SUFFIX) ->
            stringResource(R.string.adb_src_over_limit, source.removePrefix("In ").removeSuffix(AdBlockDomainInspector.OVER_LIMIT_SUFFIX))
        source.startsWith(AdBlockDomainInspector.OWN_LIST_PREFIX) ->
            stringResource(R.string.adb_src_own_list, source.removePrefix(AdBlockDomainInspector.OWN_LIST_PREFIX).removeSuffix(")"))
        else -> source
    }
}

@Composable
private fun InspectionResult(inspection: AdBlockDomainInspection, onAllow: (String) -> Unit, onBlock: (String) -> Unit) {
    val sources = inspection.matchedSources.map { sourceName(it) }.joinToString(", ")
    val isBlocked = inspection.verdict == AdBlockDomainVerdict.BLOCKED_CUSTOM ||
        inspection.verdict == AdBlockDomainVerdict.BLOCKED_FILTER
    val summary = when {
        isBlocked -> stringResource(R.string.adb_blocked_by, sources)
        inspection.verdict == AdBlockDomainVerdict.ALLOWED_BY_USER -> stringResource(R.string.adb_allowed_by_user)
        sources.isNotEmpty() -> stringResource(R.string.adb_not_blocked_src, sources)
        else -> stringResource(R.string.adb_not_blocked)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "${inspection.normalizedDomain} · $summary",
            style = MaterialTheme.typography.bodySmall,
            color = when {
                isBlocked -> AppColors.warning
                inspection.verdict == AdBlockDomainVerdict.ALLOWED_BY_USER -> AppColors.success
                else -> AppColors.textSecondary
            },
            modifier = Modifier.weight(1f)
        )
        TextButton(
            onClick = { if (isBlocked) onAllow(inspection.normalizedDomain) else onBlock(inspection.normalizedDomain) }
        ) {
            Text(if (isBlocked) stringResource(R.string.adb_allow) else stringResource(R.string.adb_block))
        }
    }
}
