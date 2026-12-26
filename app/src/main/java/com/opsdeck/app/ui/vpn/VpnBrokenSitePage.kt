package com.opsdeck.app.ui.vpn

import com.opsdeck.app.ui.components.SettingsGroup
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
import com.opsdeck.app.vpn.AdBlockDomainVerdict
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.BlockedSiteRecording

private const val VISIBLE_SITES = 5

/** Find what broke a site, allow it in one tap, and manage the sites the user allowed or blocked. */
internal fun LazyListScope.vpnBrokenSitePageItems(
    uiState: VpnUiState,
    inputs: VpnAdBlockInputs,
    recording: BlockedSiteRecording,
    canRecord: Boolean,
    actions: VpnAdBlockActions
) {
    val settings = uiState.settings
    item(key = "site_record") {
        VpnRecordingCard(recording, canRecord, settings.customAllowedDomains, onRecord = actions::setRecording, onAllow = actions::allow)
    }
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

@Composable
internal fun VpnRecordingCard(
    recording: BlockedSiteRecording,
    canRecord: Boolean,
    allowedDomains: List<String>,
    onRecord: (Boolean) -> Unit,
    onAllow: (String) -> Unit
) {
    var isConfirming by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    if (isConfirming) {
        ConfirmActionDialog(
            title = stringResource(R.string.adb_record_title),
            message = stringResource(R.string.adb_record_body),
            confirmLabel = stringResource(R.string.adb_record),
            onConfirm = { onRecord(true) },
            onDismiss = { isConfirming = false },
            destructive = false
        )
    }
    AppCard {
        CardTitle(stringResource(R.string.adb_rec_title), stringResource(R.string.adb_rec_hint))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = when {
                    recording.isRecording && recording.sites.isEmpty() -> stringResource(R.string.adb_rec_waiting)
                    recording.isRecording -> stringResource(R.string.adb_rec_running)
                    !canRecord -> stringResource(R.string.adb_rec_needs_vpn)
                    recording.sites.isNotEmpty() -> stringResource(R.string.adb_rec_last)
                    else -> ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (recording.isRecording || !canRecord) AppColors.warning else AppColors.textSecondary,
                modifier = Modifier.weight(1f)
            )
            if (recording.isRecording) {
                OutlinedButton(onClick = { onRecord(false) }) { Text(stringResource(R.string.adb_stop)) }
            } else {
                Button(onClick = { isConfirming = true }, enabled = canRecord) { Text(stringResource(R.string.adb_record)) }
            }
        }
        val shown = if (showAll) recording.sites else recording.sites.take(VISIBLE_SITES)
        shown.forEach { site ->
            key(site.domain) {
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (site.count > 1) "${site.domain} ×${site.count}" else site.domain,
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    val isAllowed = site.domain in allowedDomains
                    TextButton(onClick = { onAllow(site.domain) }, enabled = !isAllowed) {
                        Text(stringResource(if (isAllowed) R.string.adb_allowed else R.string.adb_allow))
                    }
                }
            }
        }
        if (recording.sites.size > VISIBLE_SITES) {
            TextButton(onClick = { showAll = !showAll }) {
                Text(if (showAll) stringResource(R.string.adb_show_less) else stringResource(R.string.adb_show_all, recording.sites.size))
            }
        }
    }
}

@Composable
private fun InspectionResult(inspection: AdBlockDomainInspection, onAllow: (String) -> Unit, onBlock: (String) -> Unit) {
    val sources = inspection.matchedSources.joinToString(", ")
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
