package com.opsdeck.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.EmptyState
import com.opsdeck.app.ui.components.SheetHeader
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.TagChip
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

private fun FleetNode.dnsLevel(): StatusLevel = when {
    cloudflareDns.isVerifiedMatch -> StatusLevel.OK
    cloudflareDns.isMismatch -> StatusLevel.CRITICAL
    cloudflareDns.status.equals("unverified", ignoreCase = true) -> StatusLevel.UNKNOWN
    else -> StatusLevel.WARNING
}

private fun FleetNode.dnsLabel(): String = when {
    cloudflareDns.isVerifiedMatch -> "Match"
    cloudflareDns.isMismatch -> "Mismatch"
    cloudflareDns.status.equals("unverified", ignoreCase = true) -> "Unverified"
    else -> "Missing"
}

/** Cloudflare zone records for every node; shown inside a bottom sheet from the dashboard, Services and Settings. */
@Composable
fun DnsScreen(
    nodes: List<FleetNode>,
    modifier: Modifier = Modifier,
    isSyncing: Boolean = false,
    onVerifyDns: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    isCloudflareConfigured: Boolean? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val cfConfigured = isCloudflareConfigured ?: remember(context) {
        runCatching {
            val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
            prefs.cloudflareApiToken.isNotBlank() && prefs.cloudflareZoneId.isNotBlank()
        }.getOrDefault(false)
    }
    val dnsNodes = remember(nodes) { nodes.filter { it.cloudflareDns.record.isNotBlank() } }
    val matchedCount = remember(dnsNodes) { dnsNodes.count { it.cloudflareDns.isVerifiedMatch } }
    // Problems first so they're visible without scrolling
    val ordered = remember(dnsNodes) { dnsNodes.sortedWith(compareBy({ it.dnsLevel() == StatusLevel.OK }, { it.cloudflareDns.record })) }

    Column(modifier = modifier.fillMaxSize()) {
        SheetHeader(
            title = "Cloudflare DNS",
            subtitle = "${com.opsdeck.app.config.AppCatalog.current.dnsDomain} · $matchedCount of ${dnsNodes.size} records match",
            icon = Icons.Default.Dns,
            iconTint = when {
                dnsNodes.isEmpty() -> StatusLevel.UNKNOWN.color()
                matchedCount == dnsNodes.size -> StatusLevel.OK.color()
                else -> StatusLevel.WARNING.color()
            },
            onClose = { onClose?.invoke() }
        )
        if (onVerifyDns != null) {
            Button(
                onClick = onVerifyDns,
                enabled = !isSyncing && dnsNodes.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg)
                    .heightIn(min = 48.dp)
            ) {
                if (isSyncing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = AppColors.onStatus)
                } else {
                    Icon(imageVector = Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(Spacing.sm))
                Text(if (isSyncing) "Verifying…" else "Verify & sync records")
            }
        }
        if (!cfConfigured && dnsNodes.isNotEmpty()) {
            Text(
                text = "Cloudflare API token or Zone ID not set — verification uses public DNS only until configured in Settings.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            )
        }
        if (ordered.isEmpty()) {
            EmptyState(
                icon = Icons.Default.Dns,
                title = "No DNS records configured",
                message = "Assign a Cloudflare DNS hostname to a server on the Nodes tab to verify and sync records here.",
                modifier = Modifier.fillMaxWidth()
            )
            return@Column
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.md, bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            items(ordered, key = { "${it.hostname}:${it.cloudflareDns.record}" }) { node ->
                val level = node.dnsLevel()
                AppCard(contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = node.cloudflareDns.record,
                                style = MaterialTheme.typography.titleSmall.merge(AppTextStyles.mono),
                                color = AppColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Node ${node.publicIp} · DNS ${node.cloudflareDns.dnsIp.ifBlank { "--" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (node.cloudflareDns.isMismatch) AppColors.danger else AppColors.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        StatusChip(text = node.dnsLabel(), level = level)
                    }
                    if (node.cloudflareDns.proxied) {
                        Row(modifier = Modifier.padding(top = Spacing.sm)) { TagChip(text = "Proxied by Cloudflare") }
                    }
                }
            }
        }
    }
}
