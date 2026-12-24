package com.opsdeck.app.ui.vpn

import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.vpn.AdBlockDomainInspection
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.BlockedSiteRecording
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.VpnSettings

fun LazyListScope.vpnAdBlockSectionItems(
    settings: VpnSettings,
    enabledAdBlockSet: Set<String>,
    cachedCountsByListId: Map<String, Int>,
    cachedEligibleByListId: Map<String, Int> = emptyMap(),
    listErrorsById: Map<String, String> = emptyMap(),
    adBlockCapReached: Boolean = false,
    geositeAdsCount: Int = 0,
    domainCheckInput: String = "",
    onDomainCheckInputChange: (String) -> Unit = {},
    domainInspection: AdBlockDomainInspection? = null,
    isInspectingDomain: Boolean = false,
    onCheckDomainClick: () -> Unit = {},
    onQuickAllowDomain: (String) -> Unit = {},
    onQuickBlockDomain: (String) -> Unit = {},
    isUpdatingLists: Boolean,
    customListUrlInput: String,
    onCustomListUrlInputChange: (String) -> Unit,
    customDomainInput: String,
    onCustomDomainInputChange: (String) -> Unit,
    customAllowedDomainInput: String = "",
    onCustomAllowedDomainInputChange: (String) -> Unit = {},
    isAdBlockOnlyRunning: Boolean = false,
    onToggleBlockAdOnly: (Boolean) -> Unit = {},
    onToggleBlockAdOnlyAllApps: (Boolean) -> Unit = {},
    onToggleAdBlock: (Boolean) -> Unit,
    onToggleAdBlockDns: (Boolean) -> Unit,
    onToggleStrictDnsGuard: (Boolean) -> Unit = {},
    onToggleKeepPushServices: (Boolean) -> Unit = {},
    onToggleAutoApplyRefresh: (Boolean) -> Unit = {},
    onToggleGeositeAds: (Boolean) -> Unit = {},
    onUpdateListsClick: () -> Unit,
    onToggleBuiltinList: (listId: String, checked: Boolean) -> Unit,
    onAddCustomListUrl: () -> Unit,
    onRemoveCustomListUrl: (String) -> Unit,
    onAddCustomDomain: () -> Unit,
    onRemoveCustomDomain: (String) -> Unit,
    onAddCustomAllowedDomain: () -> Unit = {},
    onRemoveCustomAllowedDomain: (String) -> Unit = {},
    onSwitchPerAppToAllApps: () -> Unit = {},
    onOpenPerAppTab: () -> Unit = {},
    recording: BlockedSiteRecording = BlockedSiteRecording(),
    canRecordBlocked: Boolean = false,
    onStartRecording: () -> Unit = {},
    onStopRecording: () -> Unit = {}
) {
    // First, because a broken site is the reason people come here
    if (settings.usesAdBlockLists()) item(key = "adblock_fix_site") {
        VpnBlockedSitesCard(
            domainCheckInput = domainCheckInput,
            onDomainCheckInputChange = onDomainCheckInputChange,
            domainInspection = domainInspection,
            isInspectingDomain = isInspectingDomain,
            onCheckDomainClick = onCheckDomainClick,
            onAllow = onQuickAllowDomain,
            onBlock = onQuickBlockDomain,
            recording = recording,
            canRecord = canRecordBlocked,
            allowedDomains = settings.customAllowedDomains,
            onStartRecording = onStartRecording,
            onStopRecording = onStopRecording
        )
    }

    item(key = "vpn_adblock_header") {
        AppCard {
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(value = settings.adBlockEnabled, role = Role.Switch, onValueChange = onToggleAdBlock),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Block, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
                    Column {
                        Text(stringResource(R.string.adb_title), style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                        Text(
                            text = stringResource(R.string.adb_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                    }
                }
                Switch(checked = settings.adBlockEnabled, onCheckedChange = null)
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.adb_only_title), style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text(
                        text = if (isAdBlockOnlyRunning) {
                            stringResource(R.string.adb_only_active)
                        } else {
                            stringResource(R.string.adb_only_hint)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isAdBlockOnlyRunning) AppColors.success else AppColors.textSecondary
                    )
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onToggleBlockAdOnly(!isAdBlockOnlyRunning) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isAdBlockOnlyRunning) AppColors.success else AppColors.primary,
                        contentColor = AppColors.onStatus
                    )
                ) {
                    Text(
                        text = if (isAdBlockOnlyRunning) stringResource(R.string.adb_only_on) else stringResource(R.string.adb_only),
                        fontSize = 12.sp
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(value = settings.effectiveAdBlockOnlyAllApps, role = Role.Switch, onValueChange = onToggleBlockAdOnlyAllApps),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.adb_only_all_title), style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text(stringResource(R.string.adb_only_all_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
                Switch(checked = settings.effectiveAdBlockOnlyAllApps, onCheckedChange = null)
            }

            if (settings.perAppMode != PerAppProxyMode.ALL_APPS) {
                Spacer(Modifier.height(8.dp))
                val perAppWarning = if (settings.effectiveAdBlockOnlyAllApps) {
                    when (settings.perAppMode) {
                        PerAppProxyMode.ONLY_SELECTED ->
                            stringResource(R.string.adb_scope_only, settings.selectedAppPackages.size)
                        PerAppProxyMode.BYPASS_SELECTED ->
                            stringResource(R.string.adb_scope_bypass, settings.selectedAppPackages.size)
                        PerAppProxyMode.ALL_APPS -> ""
                    }
                } else when (settings.perAppMode) {
                    PerAppProxyMode.ONLY_SELECTED -> if (settings.selectedAppPackages.isEmpty()) {
                        stringResource(R.string.adb_scope_empty)
                    } else {
                        stringResource(R.string.adb_scope_only_active, settings.selectedAppPackages.size)
                    }
                    PerAppProxyMode.BYPASS_SELECTED ->
                        stringResource(R.string.adb_scope_bypass_active, settings.selectedAppPackages.size)
                    PerAppProxyMode.ALL_APPS -> ""
                }
                Text(
                    text = perAppWarning,
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.warning
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onSwitchPerAppToAllApps,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.adb_use_all_apps), fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenPerAppTab,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.adb_edit_per_app), fontSize = 12.sp)
                    }
                }
            }

            if (settings.usesAdBlockLists()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = settings.useAdBlockDns, role = Role.Switch, onValueChange = onToggleAdBlockDns),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.adb_dns_title), style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text(stringResource(R.string.adb_dns_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    }
                    Switch(checked = settings.useAdBlockDns, onCheckedChange = null)
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = settings.strictAdBlockDnsGuard, role = Role.Switch, onValueChange = onToggleStrictDnsGuard),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.adb_strict_title), style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text(stringResource(R.string.adb_strict_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    }
                    Switch(checked = settings.strictAdBlockDnsGuard, onCheckedChange = null)
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = settings.keepPushServices, role = Role.Switch, onValueChange = onToggleKeepPushServices),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.adb_push_title), style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text(stringResource(R.string.adb_push_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    }
                    Switch(checked = settings.keepPushServices, onCheckedChange = null)
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = settings.adBlockAutoApplyRefresh, role = Role.Switch, onValueChange = onToggleAutoApplyRefresh),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.adb_auto_title), style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text(stringResource(R.string.adb_auto_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    }
                    Switch(checked = settings.adBlockAutoApplyRefresh, onCheckedChange = null)
                }

                Spacer(Modifier.height(8.dp))
                val isGeositeOn = settings.effectiveGeositeAdsEnabled
                val geositeLabel = if (geositeAdsCount > 0) stringResource(R.string.adb_geosite_count, geositeAdsCount) else stringResource(R.string.adb_geosite)
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = isGeositeOn, role = Role.Switch, onValueChange = onToggleGeositeAds),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(geositeLabel, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text(stringResource(R.string.adb_geosite_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    }
                    Switch(checked = isGeositeOn, onCheckedChange = null)
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = AdBlockListManager.LIST_GLOBAL_AD_FREE in enabledAdBlockSet, role = Role.Switch, onValueChange = { checked -> onToggleBuiltinList(AdBlockListManager.LIST_GLOBAL_AD_FREE, checked) }),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.adb_global_title, AdBlockListManager.GLOBAL_AD_FREE_EFFECTIVE_COUNT),
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.adb_global_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                    }
                    Switch(checked = AdBlockListManager.LIST_GLOBAL_AD_FREE in enabledAdBlockSet, onCheckedChange = null)
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = AdBlockListManager.LIST_CN_AD_FREE in enabledAdBlockSet, role = Role.Switch, onValueChange = { checked -> onToggleBuiltinList(AdBlockListManager.LIST_CN_AD_FREE, checked) }),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.adb_cn_title, AdBlockListManager.BUILTIN_CN_AD_DOMAINS.size, AdBlockListManager.BUILTIN_CN_REGEX_PATTERNS.size),
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.adb_cn_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                    }
                    Switch(checked = AdBlockListManager.LIST_CN_AD_FREE in enabledAdBlockSet, onCheckedChange = null)
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val hasRemoteSelected = settings.customAdBlockListUrls.any { it.isNotBlank() } ||
                        AdBlockListManager.BUILTIN_LISTS.any { it.id in enabledAdBlockSet && it.url.isNotBlank() }
                    val isStale = hasRemoteSelected && AdBlockListManager.isStale(settings.adBlockLastUpdatedMs)
                    val subtitle = if (!hasRemoteSelected) {
                        stringResource(R.string.adb_offline_only)
                    } else {
                        stringResource(R.string.adb_auto_update, adBlockFreshnessText(settings.adBlockLastUpdatedMs))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.adb_lists_title, settings.enabledAdBlockListIds.size + settings.customAdBlockListUrls.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = AppColors.textPrimary
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isStale) AppColors.warning else AppColors.textSecondary
                        )
                    }
                    OutlinedButton(
                        onClick = onUpdateListsClick,
                        enabled = !isUpdatingLists,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        if (isUpdatingLists) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.adb_updating), fontSize = 12.sp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.adb_update), fontSize = 12.sp)
                        }
                    }
                }
                if (adBlockCapReached) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.adb_cap),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.warning
                    )
                }
            }
        }
    }

    if (settings.usesAdBlockLists()) {
        val downloadableLists = AdBlockListManager.BUILTIN_LISTS.filter {
            it.id != AdBlockListManager.LIST_GLOBAL_AD_FREE && it.id != AdBlockListManager.LIST_CN_AD_FREE
        }
        items(items = downloadableLists, key = { "adblock_list_${it.id}" }, contentType = { "adblock_list" }) { filterList ->
            val isChecked = filterList.id in enabledAdBlockSet
            val cachedCount = cachedCountsByListId[filterList.id] ?: 0
            val eligibleCount = cachedEligibleByListId[filterList.id] ?: cachedCount
            val countSuffix = when {
                cachedCount <= 0 -> ""
                eligibleCount > cachedCount -> stringResource(R.string.adb_kept, cachedCount, eligibleCount)
                else -> stringResource(R.string.adb_domains_suffix, cachedCount)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = isChecked,
                        role = Role.Checkbox,
                        onValueChange = { checked -> onToggleBuiltinList(filterList.id, checked) }
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = isChecked, onCheckedChange = null)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${filterList.name}$countSuffix",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val listError = listErrorsById[filterList.id]
                    Text(
                        text = if (!listError.isNullOrBlank()) stringResource(R.string.adb_error, listError) else filterListDescriptionRes(filterList.id)?.let { stringResource(it) } ?: filterList.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!listError.isNullOrBlank()) AppColors.danger else AppColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        item(key = "adblock_custom_inputs") {
            AppCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customListUrlInput,
                        onValueChange = onCustomListUrlInputChange,
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.adb_add_url), fontSize = 12.sp) },
                        placeholder = { Text("https://.../list.txt", fontSize = 12.sp) }
                    )
                    OutlinedButton(
                        onClick = onAddCustomListUrl,
                        enabled = AdBlockListManager.isValidRemoteListUrl(customListUrlInput)
                    ) {
                        Text(stringResource(R.string.adb_add))
                    }
                }
                if (customListUrlInput.trim().startsWith("http://", ignoreCase = true)) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.adb_http_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.warning
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customDomainInput,
                        onValueChange = onCustomDomainInputChange,
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.adb_block_domain), fontSize = 12.sp) },
                        placeholder = { Text("ads.example.com", fontSize = 12.sp) },
                        isError = customDomainInput.isNotBlank() && AdBlockListManager.normalizeCustomDomain(customDomainInput) == null
                    )
                    OutlinedButton(
                        onClick = onAddCustomDomain,
                        enabled = AdBlockListManager.normalizeCustomDomain(customDomainInput) != null
                    ) {
                        Text(stringResource(R.string.adb_block))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customAllowedDomainInput,
                        onValueChange = onCustomAllowedDomainInputChange,
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.adb_allow_domain), fontSize = 12.sp) },
                        placeholder = { Text("example.com", fontSize = 12.sp) },
                        isError = customAllowedDomainInput.isNotBlank() && AdBlockListManager.normalizeCustomDomain(customAllowedDomainInput) == null
                    )
                    OutlinedButton(
                        onClick = onAddCustomAllowedDomain,
                        enabled = AdBlockListManager.normalizeCustomDomain(customAllowedDomainInput) != null
                    ) {
                        Text(stringResource(R.string.adb_allow))
                    }
                }
            }
        }

        if (settings.customAdBlockListUrls.isNotEmpty()) {
            items(items = settings.customAdBlockListUrls, key = { "adblock_url_$it" }) { url ->
                val customId = AdBlockListManager.customListId(url)
                val customCount = cachedCountsByListId[customId] ?: 0
                val customError = listErrorsById[customId]
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = url,
                            style = AppTextStyles.mono,
                            color = AppColors.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when {
                                !customError.isNullOrBlank() -> stringResource(R.string.adb_error, customError)
                                customCount > 0 -> stringResource(R.string.adb_domains, customCount)
                                else -> stringResource(R.string.adb_not_downloaded)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (!customError.isNullOrBlank()) AppColors.danger else AppColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { onRemoveCustomListUrl(url) }) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.adb_remove_list), tint = AppColors.danger, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        if (settings.customBlockedDomains.isNotEmpty()) {
            items(items = settings.customBlockedDomains, key = { "adblock_dom_$it" }) { domain ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        domain,
                        style = AppTextStyles.mono,
                        color = AppColors.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { onRemoveCustomDomain(domain) }) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.adb_unblock, domain), tint = AppColors.danger, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        if (settings.customAllowedDomains.isNotEmpty()) {
            items(items = settings.customAllowedDomains, key = { "adblock_allow_$it" }) { domain ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        stringResource(R.string.adb_allow_row, domain),
                        style = AppTextStyles.mono,
                        color = AppColors.success,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { onRemoveCustomAllowedDomain(domain) }) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.adb_remove_allowed, domain), tint = AppColors.danger, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}
