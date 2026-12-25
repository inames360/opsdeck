package com.opsdeck.app.ui.vpn

import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.vpn.AdBlockDomainInspection
import com.opsdeck.app.vpn.AdBlockDomainVerdict
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.BlockedSiteRecording

private const val VISIBLE_SITES = 5

/** First card of the AdBlock tab: check one domain, or record what is being blocked, and allow it in one tap. */
@Composable
internal fun VpnBlockedSitesCard(
    domainCheckInput: String,
    onDomainCheckInputChange: (String) -> Unit,
    domainInspection: AdBlockDomainInspection?,
    isInspectingDomain: Boolean,
    onCheckDomainClick: () -> Unit,
    onAllow: (String) -> Unit,
    onBlock: (String) -> Unit,
    recording: BlockedSiteRecording,
    canRecord: Boolean,
    allowedDomains: List<String>,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit
) {
    var confirmRecord by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    if (confirmRecord) {
        ConfirmActionDialog(
            title = stringResource(R.string.adb_record_title),
            message = stringResource(R.string.adb_record_body),
            confirmLabel = stringResource(R.string.adb_record),
            onConfirm = onStartRecording,
            onDismiss = { confirmRecord = false },
            destructive = false
        )
    }
    AppCard {
        SectionHeader(
            title = stringResource(R.string.adb_fix_title),
            subtitle = stringResource(R.string.adb_fix_subtitle)
        )
        Spacer(Modifier.height(8.dp))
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
                label = { Text(stringResource(R.string.adb_test_domain), fontSize = 12.sp) },
                placeholder = { Text("ads.example.com", fontSize = 12.sp) },
                isError = domainCheckInput.isNotBlank() && AdBlockListManager.normalizeCustomDomain(domainCheckInput) == null
            )
            OutlinedButton(
                onClick = onCheckDomainClick,
                enabled = !isInspectingDomain && AdBlockListManager.normalizeCustomDomain(domainCheckInput) != null
            ) {
                if (isInspectingDomain) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.adb_check))
                }
            }
        }
        if (domainInspection != null && domainInspection.verdict != AdBlockDomainVerdict.INVALID) {
            InspectionResult(domainInspection, onAllow, onBlock)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = when {
                    recording.isRecording && recording.sites.isEmpty() -> stringResource(R.string.adb_rec_waiting)
                    recording.isRecording -> stringResource(R.string.adb_rec_running)
                    !canRecord -> stringResource(R.string.adb_rec_needs_vpn)
                    recording.sites.isNotEmpty() -> stringResource(R.string.adb_rec_last)
                    else -> stringResource(R.string.adb_rec_hint)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (recording.isRecording) AppColors.warning else AppColors.textSecondary,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { if (recording.isRecording) onStopRecording() else confirmRecord = true },
                enabled = recording.isRecording || canRecord
            ) {
                Text(if (recording.isRecording) stringResource(R.string.adb_stop) else stringResource(R.string.adb_record))
            }
        }
        val shown = if (showAll) recording.sites else recording.sites.take(VISIBLE_SITES)
        shown.forEach { site ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (site.count > 1) "${site.domain} ×${site.count}" else site.domain,
                    style = AppTextStyles.mono,
                    fontSize = 12.sp,
                    color = AppColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                val isAllowed = site.domain in allowedDomains
                TextButton(onClick = { onAllow(site.domain) }, enabled = !isAllowed) {
                    Text(if (isAllowed) stringResource(R.string.adb_allowed) else stringResource(R.string.adb_allow))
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
