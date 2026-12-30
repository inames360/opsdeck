package com.opsdeck.app.ui.vpn

import com.opsdeck.app.ui.components.SettingsGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.AdBlockFilterList
import com.opsdeck.app.vpn.AdBlockListManager

/** Lists that are downloaded; the two built-in ones have switches on the Block ads page. */
internal fun downloadableFilterLists(): List<AdBlockFilterList> = AdBlockListManager.BUILTIN_LISTS.filter {
    it.id != AdBlockListManager.LIST_GLOBAL_AD_FREE && it.id != AdBlockListManager.LIST_CN_AD_FREE
}

internal fun LazyListScope.vpnFilterListsPageItems(uiState: VpnUiState, inputs: VpnAdBlockInputs, actions: VpnAdBlockActions) {
    val settings = uiState.settings
    item(key = "lists_status") {
        AppCard {
            FilterListsStatus(uiState, onUpdate = actions::updateLists)
            SwitchRow(
                title = stringResource(R.string.adb_auto_title),
                subtitle = stringResource(R.string.adb_auto_hint),
                checked = settings.adBlockAutoApplyRefresh,
                onCheckedChange = { actions.change(settings.copy(adBlockAutoApplyRefresh = it), needsReconnect = false) },
                modifier = Modifier.padding(top = 12.dp),
                titleStyle = MaterialTheme.typography.titleSmall
            )
        }
    }
    item(key = "lists_builtin") {
        AppCard(contentPadding = PaddingValues(vertical = 4.dp)) {
            downloadableFilterLists().forEach { list ->
                FilterListRow(
                    list = list,
                    isOn = list.id in settings.enabledAdBlockListIds,
                    cached = uiState.cachedCountsByListId[list.id] ?: 0,
                    eligible = uiState.cachedEligibleByListId[list.id] ?: 0,
                    error = uiState.adBlockListErrors[list.id],
                    hasFailed = list.id in uiState.failedListIds,
                    isDownloaded = list.id in uiState.downloadedListIds,
                    onToggle = { actions.toggleList(list.id, it) }
                )
            }
        }
    }
    item(key = "lists_own") {
        SettingsGroup(stringResource(R.string.adb_own_lists)) {
            settings.customAdBlockListUrls.forEach { url ->
                key(url) {
                    val id = AdBlockListManager.customListId(url)
                    val error = uiState.adBlockListErrors[id]
                    val count = uiState.cachedCountsByListId[id] ?: 0
                    RemovableRow(
                        title = url,
                        hint = when {
                            !error.isNullOrBlank() -> stringResource(R.string.adb_error, error)
                            count > 0 && id in uiState.failedListIds -> stringResource(R.string.adb_old_copy, count)
                            count > 0 -> stringResource(R.string.adb_domains, count)
                            id in uiState.downloadedListIds -> stringResource(R.string.adb_nothing_new)
                            else -> stringResource(R.string.adb_not_downloaded)
                        },
                        hintColor = if (error.isNullOrBlank()) AppColors.textSecondary else AppColors.danger,
                        removeLabel = stringResource(R.string.adb_remove_list),
                        onRemove = { actions.removeListUrl(url) }
                    )
                }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = inputs.listUrl,
                        onValueChange = { inputs.listUrl = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.adb_add_url)) },
                        placeholder = { Text("https://.../list.txt") }
                    )
                    OutlinedButton(onClick = actions::addListUrl, enabled = AdBlockListManager.isValidRemoteListUrl(inputs.listUrl)) {
                        Text(stringResource(R.string.adb_add))
                    }
                }
                if (inputs.listUrl.trim().startsWith("http://", ignoreCase = true)) {
                    Text(
                        text = stringResource(R.string.adb_http_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.warning,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterListsStatus(uiState: VpnUiState, onUpdate: () -> Unit) {
    val settings = uiState.settings
    val hasDownloads = settings.customAdBlockListUrls.any { it.isNotBlank() } || downloadableFilterLists().any { it.id in settings.enabledAdBlockListIds }
    val isStale = hasDownloads && AdBlockListManager.isStale(settings.adBlockLastUpdatedMs)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (hasDownloads) adBlockFreshnessText(settings.adBlockLastUpdatedMs) else stringResource(R.string.adb_offline_only),
                style = MaterialTheme.typography.titleSmall,
                color = if (isStale) AppColors.warning else AppColors.textPrimary
            )
            Text(stringResource(R.string.adb_auto_update), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        }
        OutlinedButton(onClick = onUpdate, enabled = !uiState.isUpdatingLists) {
            if (uiState.isUpdatingLists) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(if (uiState.isUpdatingLists) R.string.adb_updating else R.string.adb_update))
        }
    }
    if (uiState.adBlockCapReached) {
        Text(
            text = stringResource(R.string.adb_cap),
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.warning,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun FilterListRow(list: AdBlockFilterList, isOn: Boolean, cached: Int, eligible: Int, error: String?, hasFailed: Boolean, isDownloaded: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .toggleable(value = isOn, role = Role.Checkbox, onValueChange = onToggle)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(list.name, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Text(
                text = filterListDescriptionRes(list.id)?.let { stringResource(it) } ?: list.description,
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
            when {
                isOn && !error.isNullOrBlank() ->
                    Text(stringResource(R.string.adb_error, error), style = MaterialTheme.typography.bodySmall, color = AppColors.danger, maxLines = 2, overflow = TextOverflow.Ellipsis)
                isOn && cached <= 0 && isDownloaded -> Text(stringResource(R.string.adb_nothing_new), style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted)
                isOn && cached <= 0 -> Text(stringResource(R.string.adb_not_downloaded), style = MaterialTheme.typography.bodySmall, color = AppColors.warning)
                isOn && hasFailed -> Text(stringResource(R.string.adb_old_copy, cached), style = MaterialTheme.typography.bodySmall, color = AppColors.warning)
                cached > 0 -> Text(
                    text = if (eligible > cached) stringResource(R.string.adb_kept, cached, eligible) else stringResource(R.string.adb_domains, cached),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textMuted
                )
            }
        }
        Checkbox(checked = isOn, onCheckedChange = null)
    }
}

/** An entry of the user with a button that removes it. */
@Composable
internal fun RemovableRow(
    title: String,
    hint: String,
    removeLabel: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    hintColor: Color = AppColors.textSecondary
) {
    Row(modifier = modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = hintColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Default.Close, contentDescription = removeLabel, tint = AppColors.textSecondary, modifier = Modifier.size(20.dp))
        }
    }
}
