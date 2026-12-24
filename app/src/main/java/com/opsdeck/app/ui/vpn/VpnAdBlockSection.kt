package com.opsdeck.app.ui.vpn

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
import com.opsdeck.app.vpn.AdBlockDomainVerdict
import com.opsdeck.app.vpn.AdBlockListManager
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
    onOpenPerAppTab: () -> Unit = {}
) {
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
                        Text("AdBlock & Filter Lists", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                        Text(
                            text = "Xray blackhole + bundled geosite ads + EasyList filters",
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
                    Text("Block Ad Only (No VPN)", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text(
                        text = if (isAdBlockOnlyRunning) {
                            "Active · Blocking ads locally with direct internet"
                        } else {
                            "Filter ads on-device without routing traffic through a remote VPN server"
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
                        text = if (isAdBlockOnlyRunning) "Block Ad Only: ON" else "Block Ad Only",
                        fontSize = 11.sp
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
                    Text("Block Ad Only filters all apps", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text("Ignore VPN Per-App filter when running Block Ad Only", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
                Switch(checked = settings.effectiveAdBlockOnlyAllApps, onCheckedChange = null)
            }

            if (settings.perAppMode != PerAppProxyMode.ALL_APPS) {
                Spacer(Modifier.height(8.dp))
                val perAppWarning = if (settings.effectiveAdBlockOnlyAllApps) {
                    when (settings.perAppMode) {
                        PerAppProxyMode.ONLY_SELECTED ->
                            "Block Ad Only filters all apps. VPN + AdBlock only filters ${settings.selectedAppPackages.size} selected app(s)."
                        PerAppProxyMode.BYPASS_SELECTED ->
                            "Block Ad Only filters all apps. VPN + AdBlock bypasses ${settings.selectedAppPackages.size} app(s) — use All Apps + Split Routing (LAN+CN) to filter CN apps like Douyin over VPN."
                        PerAppProxyMode.ALL_APPS -> ""
                    }
                } else when (settings.perAppMode) {
                    PerAppProxyMode.ONLY_SELECTED -> if (settings.selectedAppPackages.isEmpty()) {
                        "Per-App Proxy is 'Only Selected (0 apps)' — Block Ad Only & VPN cannot start until apps are selected or switched to All Apps."
                    } else {
                        "Per-App scope active: only ${settings.selectedAppPackages.size} selected app(s) enter the tunnel — all other apps bypass AdBlock."
                    }
                    PerAppProxyMode.BYPASS_SELECTED ->
                        "Per-App scope active: ${settings.selectedAppPackages.size} bypassed app(s) skip AdBlock."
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
                        Text("Use All Apps", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenPerAppTab,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Edit Per-App", fontSize = 11.sp)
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
                        Text("Ad-blocking DNS (ControlD 76.76.2.2)", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text("Extra DNS-level ad & tracker filtering", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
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
                        Text("Strict DNS Guard (DoT, DoH & HTTPDNS)", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text("Block external port 853, DoH & app HTTPDNS so apps cannot bypass AdBlock", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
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
                        Text("Keep push services (JPush, Getui)", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text("Turn on if Chinese apps miss notifications. Geosite ads are then blocked on connect, not at DNS", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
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
                        Text("Auto-apply list updates when idle", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text("Quietly reload active tunnel when screen is off after Wi-Fi refresh", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    }
                    Switch(checked = settings.adBlockAutoApplyRefresh, onCheckedChange = null)
                }

                Spacer(Modifier.height(8.dp))
                val isGeositeOn = settings.effectiveGeositeAdsEnabled
                val geositeLabel = if (geositeAdsCount > 0) "Xray Geosite Ads · $geositeAdsCount rules" else "Xray Geosite Ads"
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(value = isGeositeOn, role = Role.Switch, onValueChange = onToggleGeositeAds),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(geositeLabel, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                        Text("Bundled geosite:category-ads-all database (offline)", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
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
                            text = "Global Ad-Free · ${AdBlockListManager.GLOBAL_AD_FREE_EFFECTIVE_COUNT} domains",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary
                        )
                        Text(
                            text = "Google/Meta, Xray defaults & international mobile ad SDKs (offline)",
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
                            text = "CN Apps Ad-Free · ${AdBlockListManager.BUILTIN_CN_AD_DOMAINS.size} domains + ${AdBlockListManager.BUILTIN_CN_REGEX_PATTERNS.size} patterns",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary
                        )
                        Text(
                            text = "Douyin/ByteDance, Kuaishou, Xiaohongshu, Tencent, Baidu, Alibaba, JD & CN SDKs (offline)",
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
                        "Offline lists active · no remote lists selected"
                    } else {
                        "${AdBlockListManager.formatFreshnessLabel(settings.adBlockLastUpdatedMs)} · Auto-updates on Wi-Fi every 3d"
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Filter lists (${settings.enabledAdBlockListIds.size + settings.customAdBlockListUrls.size} selected)",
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
                            Text("Updating…", fontSize = 11.sp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Update lists", fontSize = 11.sp)
                        }
                    }
                }
                if (adBlockCapReached) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "60,000 global domain cap reached — later enabled lists are truncated. Disable overlapping lists for full coverage.",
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
                eligibleCount > cachedCount -> " · kept $cachedCount of $eligibleCount"
                else -> " · $cachedCount domains"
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
                        text = if (!listError.isNullOrBlank()) "Error: $listError" else filterList.description,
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
                        value = domainCheckInput,
                        onValueChange = onDomainCheckInputChange,
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("Test a domain", fontSize = 12.sp) },
                        placeholder = { Text("ads.example.com", fontSize = 11.sp) },
                        isError = domainCheckInput.isNotBlank() && AdBlockListManager.normalizeCustomDomain(domainCheckInput) == null
                    )
                    OutlinedButton(
                        onClick = onCheckDomainClick,
                        enabled = !isInspectingDomain && AdBlockListManager.normalizeCustomDomain(domainCheckInput) != null
                    ) {
                        if (isInspectingDomain) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Check")
                        }
                    }
                }
                if (domainInspection != null && domainInspection.verdict != AdBlockDomainVerdict.INVALID) {
                    Spacer(Modifier.height(6.dp))
                    val summaryText = when (domainInspection.verdict) {
                        AdBlockDomainVerdict.ALLOWED_BY_USER -> "Allowed by User Allowlist"
                        AdBlockDomainVerdict.BLOCKED_CUSTOM -> "Blocked by ${domainInspection.matchedSources.joinToString(", ")}"
                        AdBlockDomainVerdict.BLOCKED_FILTER -> "Blocked by ${domainInspection.matchedSources.joinToString(", ")}"
                        AdBlockDomainVerdict.NOT_BLOCKED -> if (domainInspection.matchedSources.isNotEmpty()) {
                            "Not blocked · ${domainInspection.matchedSources.joinToString(", ")}"
                        } else {
                            "Not blocked by current rules"
                        }
                        AdBlockDomainVerdict.INVALID -> ""
                    }
                    val summaryColor = when (domainInspection.verdict) {
                        AdBlockDomainVerdict.ALLOWED_BY_USER -> AppColors.success
                        AdBlockDomainVerdict.BLOCKED_CUSTOM, AdBlockDomainVerdict.BLOCKED_FILTER -> AppColors.warning
                        AdBlockDomainVerdict.NOT_BLOCKED, AdBlockDomainVerdict.INVALID -> AppColors.textSecondary
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${domainInspection.normalizedDomain} · $summaryText",
                            style = MaterialTheme.typography.bodySmall,
                            color = summaryColor,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        val isBlocked = domainInspection.verdict == AdBlockDomainVerdict.BLOCKED_CUSTOM ||
                            domainInspection.verdict == AdBlockDomainVerdict.BLOCKED_FILTER
                        OutlinedButton(
                            onClick = {
                                if (isBlocked) onQuickAllowDomain(domainInspection.normalizedDomain)
                                else onQuickBlockDomain(domainInspection.normalizedDomain)
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(if (isBlocked) "Allow" else "Block", fontSize = 11.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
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
                        label = { Text("Add custom list URL", fontSize = 12.sp) },
                        placeholder = { Text("https://.../list.txt", fontSize = 11.sp) }
                    )
                    OutlinedButton(
                        onClick = onAddCustomListUrl,
                        enabled = AdBlockListManager.isValidRemoteListUrl(customListUrlInput)
                    ) {
                        Text("Add")
                    }
                }
                if (customListUrlInput.trim().startsWith("http://", ignoreCase = true)) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Plain http:// filter URLs are unencrypted — prefer https://",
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
                        label = { Text("Block single domain", fontSize = 12.sp) },
                        placeholder = { Text("ads.example.com", fontSize = 11.sp) },
                        isError = customDomainInput.isNotBlank() && AdBlockListManager.normalizeCustomDomain(customDomainInput) == null
                    )
                    OutlinedButton(
                        onClick = onAddCustomDomain,
                        enabled = AdBlockListManager.normalizeCustomDomain(customDomainInput) != null
                    ) {
                        Text("Block")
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
                        label = { Text("Allow domain (never block)", fontSize = 12.sp) },
                        placeholder = { Text("example.com", fontSize = 11.sp) },
                        isError = customAllowedDomainInput.isNotBlank() && AdBlockListManager.normalizeCustomDomain(customAllowedDomainInput) == null
                    )
                    OutlinedButton(
                        onClick = onAddCustomAllowedDomain,
                        enabled = AdBlockListManager.normalizeCustomDomain(customAllowedDomainInput) != null
                    ) {
                        Text("Allow")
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
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when {
                                !customError.isNullOrBlank() -> "Error: $customError"
                                customCount > 0 -> "$customCount domains"
                                else -> "Not downloaded yet"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (!customError.isNullOrBlank()) AppColors.danger else AppColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { onRemoveCustomListUrl(url) }) {
                        Icon(Icons.Default.Close, contentDescription = "Remove list", tint = AppColors.danger, modifier = Modifier.size(16.dp))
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
                        Icon(Icons.Default.Close, contentDescription = "Unblock $domain", tint = AppColors.danger, modifier = Modifier.size(16.dp))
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
                        "Allow · $domain",
                        style = AppTextStyles.mono,
                        color = AppColors.success,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { onRemoveCustomAllowedDomain(domain) }) {
                        Icon(Icons.Default.Close, contentDescription = "Remove $domain from allowlist", tint = AppColors.danger, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}
