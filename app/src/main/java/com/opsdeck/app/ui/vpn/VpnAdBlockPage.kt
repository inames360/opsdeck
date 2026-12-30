package com.opsdeck.app.ui.vpn

import com.opsdeck.app.ui.components.SettingsGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnSettings

/** The main switch is in the title bar, or on top when the page is a tab of its own. Filter lists and the check of a broken site have their own pages. */
internal fun LazyListScope.vpnAdBlockPageItems(
    settings: VpnSettings,
    showsMainSwitch: Boolean,
    isBlocking: Boolean,
    /** The server in use, if its own ad setting wins over the switch. */
    adServer: VpnProfile?,
    geositeRuleCount: Int,
    isAdsOnlyRunning: Boolean,
    /** Null while the tunnel runs or Block ads is off. */
    start: AdBlockStart?,
    actions: VpnAdBlockActions,
    onToggleAdsOnly: (Boolean) -> Unit,
    onOpen: (VpnPage) -> Unit
) {
    if (showsMainSwitch) {
        item(key = "ads_main") {
            AppCard(contentPadding = PaddingValues(vertical = 4.dp)) {
                AdSwitch(R.string.vpn_page_adblock, R.string.adb_main_hint, settings.adBlockEnabled) { actions.change(settings.copy(adBlockEnabled = it)) }
            }
        }
    }
    item(key = "ads_today") { VpnBlockedSitesCard(settings, isBlocking, adServer, start, onAllow = actions::allow) }
    // Without a way to start, the card above says it when this server blocks nothing
    if (adServer != null && (isBlocking || start != null || settings.effectiveAdBlock(adServer))) {
        item(key = "ads_by_server") {
            AppCard {
                Text(
                    text = stringResource(if (settings.effectiveAdBlock(adServer)) R.string.adb_server_on else R.string.adb_server_off, adServer.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppColors.warning
                )
            }
        }
    }
    if (settings.usesAdBlockLists()) {
        item(key = "ads_broken_site") {
            AppCard(contentPadding = PaddingValues(0.dp)) {
                NavRow(
                    title = stringResource(R.string.adb_fix_title),
                    hint = stringResource(R.string.adb_fix_subtitle),
                    icon = Icons.Default.TravelExplore,
                    onClick = { onOpen(VpnPage.BROKEN_SITE) }
                )
            }
        }
        if (settings.perAppMode != PerAppProxyMode.ALL_APPS) {
            item(key = "ads_scope") { AdBlockScopeCard(settings, onUseAllApps = actions::useAllApps, onEditApps = { onOpen(VpnPage.APPS) }) }
        }
        item(key = "ads_what") {
            SettingsGroup(stringResource(R.string.adb_what)) {
                AdSwitch(R.string.adb_global_title, R.string.adb_global_hint, AdBlockListManager.LIST_GLOBAL_AD_FREE in settings.enabledAdBlockListIds) {
                    actions.toggleList(AdBlockListManager.LIST_GLOBAL_AD_FREE, it)
                }
                AdSwitch(R.string.adb_cn_title, R.string.adb_cn_hint, AdBlockListManager.LIST_CN_AD_FREE in settings.enabledAdBlockListIds) {
                    actions.toggleList(AdBlockListManager.LIST_CN_AD_FREE, it)
                }
                SwitchRow(
                    title = stringResource(R.string.adb_geosite),
                    subtitle = if (geositeRuleCount > 0) stringResource(R.string.adb_geosite_count, geositeRuleCount) else stringResource(R.string.adb_geosite_hint),
                    checked = settings.effectiveGeositeAdsEnabled,
                    onCheckedChange = { actions.change(settings.copy(geositeAdsEnabled = it)) },
                    modifier = SWITCH_PADDING,
                    titleStyle = MaterialTheme.typography.titleSmall
                )
                NavRow(
                    title = stringResource(R.string.adb_lists_title),
                    hint = filterListsSummary(settings),
                    onClick = { onOpen(VpnPage.FILTER_LISTS) }
                )
            }
        }
        item(key = "ads_stronger") {
            SettingsGroup(stringResource(R.string.adb_stronger)) {
                AdSwitch(R.string.adb_dns_title, R.string.adb_dns_hint, settings.useAdBlockDns) { actions.change(settings.copy(useAdBlockDns = it)) }
                AdSwitch(R.string.adb_strict_title, R.string.adb_strict_hint, settings.strictAdBlockDnsGuard) { actions.change(settings.copy(strictAdBlockDnsGuard = it)) }
                AdSwitch(R.string.adb_push_title, R.string.adb_push_hint, settings.keepPushServices) { actions.change(settings.copy(keepPushServices = it)) }
            }
        }
    } else {
        item(key = "ads_off") {
            AppCard {
                Text(stringResource(R.string.adb_off_title), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
                Text(stringResource(R.string.adb_off_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            }
        }
    }
    item(key = "ads_only") {
        SettingsGroup(stringResource(R.string.adb_only_title)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.adb_only), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
                    Text(
                        text = stringResource(if (isAdsOnlyRunning) R.string.adb_only_active else R.string.adb_only_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isAdsOnlyRunning) AppColors.success else AppColors.textSecondary
                    )
                }
                OutlinedButton(onClick = { onToggleAdsOnly(!isAdsOnlyRunning) }) {
                    Text(stringResource(if (isAdsOnlyRunning) R.string.adb_only_stop else R.string.adb_only_start))
                }
            }
            AdSwitch(R.string.adb_only_all_title, R.string.adb_only_all_hint, settings.effectiveAdBlockOnlyAllApps) {
                actions.change(settings.copy(adBlockOnlyAllApps = it), needsReconnect = isAdsOnlyRunning)
            }
        }
    }
}

private val SWITCH_PADDING = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)

@Composable
private fun AdSwitch(title: Int, hint: Int, checked: Boolean, onChange: (Boolean) -> Unit) = SwitchRow(
    title = stringResource(title),
    subtitle = stringResource(hint),
    checked = checked,
    onCheckedChange = onChange,
    modifier = SWITCH_PADDING,
    titleStyle = MaterialTheme.typography.titleSmall
)

/** With only some apps in the VPN, ads stay in the others. */
@Composable
private fun AdBlockScopeCard(settings: VpnSettings, onUseAllApps: () -> Unit, onEditApps: () -> Unit) {
    val count = settings.selectedAppPackages.size
    val isOnly = settings.perAppMode == PerAppProxyMode.ONLY_SELECTED
    val text = when {
        settings.effectiveAdBlockOnlyAllApps -> stringResource(if (isOnly) R.string.adb_scope_only else R.string.adb_scope_bypass, count)
        isOnly && count == 0 -> stringResource(R.string.adb_scope_empty)
        else -> stringResource(if (isOnly) R.string.adb_scope_only_active else R.string.adb_scope_bypass_active, count)
    }
    AppCard(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = AppColors.warning)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onEditApps) { Text(stringResource(R.string.adb_edit_per_app)) }
            TextButton(onClick = onUseAllApps) { Text(stringResource(R.string.adb_use_all_apps)) }
        }
    }
}

/** "4 on · Updated 2 days ago"; the two built-in switches are not counted because they have their own rows. */
@Composable
private fun filterListsSummary(settings: VpnSettings): String {
    val count = downloadableFilterLists().count { it.id in settings.enabledAdBlockListIds } + settings.customAdBlockListUrls.count { it.isNotBlank() }
    if (count == 0) return stringResource(R.string.vpn_off)
    return "${stringResource(R.string.adb_lists_on, count)} · ${adBlockFreshnessText(settings.adBlockLastUpdatedMs)}"
}
