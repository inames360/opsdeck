package com.opsdeck.app.ui.dashboard

import androidx.compose.foundation.layout.fillMaxWidth
import com.opsdeck.app.ui.components.SectionTitle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.PhoneStatus
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.color
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.TunnelRouter
import com.opsdeck.app.vpn.VpnConnectionState
import java.util.Locale

@Composable
fun PhoneStatusCard(phone: PhoneStatus, routingMode: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vpnState = OpsDeckVpnService.state.collectAsStateWithLifecycle().value.state
    // Android runs one VPN at a time, so that of OpsDeck turns Tailscale off. As a local proxy it is no VPN
    val isOwnVpnOn = remember(vpnState) {
        (vpnState == VpnConnectionState.CONNECTED || vpnState == VpnConnectionState.CONNECTING) &&
            TunnelRouter.needsTun(AppContainer.get(context).securityPreferences.loadVpnSettings())
    }
    val needsVpn = lacksTailscale(routingMode, phone.isVpnActive, isOwnVpnOn)
    Column(modifier = modifier) {
        SectionTitle("This phone")
        Spacer(Modifier.height(Spacing.xs))
        AppCard(modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            PhoneFact(
                icon = if (phone.isCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                label = "Battery",
                value = if (phone.batteryPercent >= 0) "${phone.batteryPercent}%" else "--",
                detail = buildString {
                    append(if (phone.isCharging) "Charging" else "On battery")
                    if (phone.batteryTempC > 0) append(String.format(Locale.US, " · %.0f°C", phone.batteryTempC))
                },
                level = when {
                    phone.batteryPercent < 0 -> StatusLevel.UNKNOWN
                    phone.batteryPercent <= 15 && !phone.isCharging -> StatusLevel.WARNING
                    else -> StatusLevel.OK
                },
                modifier = Modifier.weight(1f)
            )
            PhoneFact(
                icon = if (phone.networkType == "Wi-Fi") Icons.Default.Wifi else Icons.Default.SettingsEthernet,
                label = "Network",
                value = phone.networkType,
                detail = if (phone.isMetered) "Metered" else "Not metered",
                level = if (phone.isOnline) StatusLevel.OK else StatusLevel.CRITICAL,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(Spacing.md))
        HorizontalDivider(color = AppColors.outline.copy(alpha = 0.6f))
        Spacer(Modifier.height(Spacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = Icons.Default.VpnLock, contentDescription = null, tint = AppColors.textSecondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "VPN / Tailscale", style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
                Text(
                    text = when {
                        needsVpn && isOwnVpnOn -> "OpsDeck VPN is on, so Tailscale is off. Nodes are only reachable through Tailscale"
                        needsVpn -> "Turn on Tailscale: nodes are only reachable through it"
                        phone.isVpnActive -> "Nodes are reached by ${routingLabel(routingMode)}"
                        else -> "Nodes are reached by ${routingLabel(routingMode)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (needsVpn) AppColors.danger else AppColors.textSecondary
                )
            }
            StatusChip(
                text = if (phone.isVpnActive) "On" else "Off",
                level = when {
                    needsVpn -> StatusLevel.CRITICAL
                    phone.isVpnActive -> StatusLevel.OK
                    else -> StatusLevel.UNKNOWN
                }
            )
        }
        }
    }
}

/** Nodes are only reached through Tailscale, and it is not on. */
internal fun lacksTailscale(routingMode: String, isVpnActive: Boolean, isOwnVpnOn: Boolean): Boolean =
    routingMode == "tailscale" && (!isVpnActive || isOwnVpnOn)

private fun routingLabel(mode: String): String = when (mode) {
    "public" -> "public IP"
    "tailscale" -> "Tailscale only"
    else -> "Tailscale first, then public IP"
}

@Composable
private fun PhoneFact(
    icon: ImageVector,
    label: String,
    value: String,
    detail: String,
    level: StatusLevel,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Icon(imageVector = icon, contentDescription = null, tint = level.color(), modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(Spacing.sm))
        Column {
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = AppColors.textSecondary)
            Text(text = value, style = AppTextStyles.metricMedium, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(text = detail, style = MaterialTheme.typography.bodySmall, color = AppColors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
