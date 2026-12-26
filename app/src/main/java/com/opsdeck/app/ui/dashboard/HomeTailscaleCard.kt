package com.opsdeck.app.ui.dashboard

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.model.TailscaleConnState
import com.opsdeck.app.model.TailscaleStatusParser
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing

/** Home dashboard card: read-only Tailscale status. Tapping opens the Tailscale app; OpsDeck never controls it. */
@Composable
fun HomeTailscaleCard(modifier: Modifier = Modifier, viewModel: TailscaleStatusViewModel = viewModel()) {
    val context = LocalContext.current
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val local = ui.local
    val (statusText, level) = when (local.state) {
        TailscaleConnState.CONNECTED -> local.state.label to StatusLevel.OK
        TailscaleConnState.OTHER_VPN_ACTIVE -> local.state.label to StatusLevel.WARNING
        TailscaleConnState.STOPPED -> local.state.label to StatusLevel.UNKNOWN
        TailscaleConnState.NOT_INSTALLED -> (if (ui.loaded) local.state.label else "Checking…") to StatusLevel.UNKNOWN
    }
    val openTailscale: (() -> Unit)? = if (local.installed) {
        {
            val launch = context.packageManager.getLaunchIntentForPackage(TailscaleStatusParser.TAILSCALE_PACKAGE)
            if (launch != null) {
                runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { e -> SafeLog.w("HomeTailscaleCard", "open Tailscale", e) }
            }
        }
    } else {
        null
    }

    // Nothing to show or open without the app
    if (ui.loaded && !local.installed) return

    AppCard(
        modifier = modifier,
        onClick = openTailscale,
        onClickLabel = if (openTailscale != null) "Open Tailscale" else null,
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Hub,
                contentDescription = null,
                tint = if (local.state == TailscaleConnState.CONNECTED) AppColors.success else AppColors.textSecondary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = "Tailscale",
                style = MaterialTheme.typography.titleSmall,
                color = AppColors.textPrimary,
                modifier = Modifier.weight(1f)
            )
            StatusChip(text = statusText, level = level)
        }
        Spacer(Modifier.height(Spacing.sm))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            tailscaleFacts(ui).forEach { (label, value) -> TailscaleFact(label, value) }
        }
    }
}

/** The label/value lines under the card header, in display order. */
internal fun tailscaleFacts(ui: TailscaleCardState): List<Pair<String, String>> {
    val local = ui.local
    val tailnet = ui.peers?.tailnetDnsName?.takeIf { it.isNotBlank() }
        ?: local.tailnetDnsName.takeIf { it.isNotBlank() }
        ?: ui.apiTailnet
    return buildList {
        when (local.state) {
            TailscaleConnState.CONNECTED -> {
                add("Tailnet" to tailnet.ifBlank { "MagicDNS off" })
                add("IPv4" to local.ipv4.ifBlank { "--" })
                add("IPv6" to local.ipv6.ifBlank { "--" })
                add("Exit Node" to if (local.exitNodeInUse) "Enabled" else "Disabled")
            }
            TailscaleConnState.OTHER_VPN_ACTIVE -> add(
                "Note" to if (local.opsDeckVpnActive) {
                    "OpsDeck VPN is on. Android runs one VPN at a time."
                } else {
                    "Another VPN is active. Android runs one VPN at a time."
                }
            )
            TailscaleConnState.STOPPED -> add("Note" to "Turn Tailscale on in the Tailscale app")
            TailscaleConnState.NOT_INSTALLED -> if (ui.loaded) add("Note" to "Install the Tailscale app to see status here")
        }
        if (local.installed) {
            val peers = ui.peers
            add("Peers Online" to if (peers != null) "${peers.online}/${peers.total}" else ui.peersNote.ifBlank { "--" })
        }
    }
}

@Composable
private fun TailscaleFact(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary,
            modifier = Modifier.weight(0.35f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.65f)
        )
    }
}
