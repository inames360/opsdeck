package com.opsdeck.app.ui.vpn

import android.content.Intent
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.components.SegmentedChoice
import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.LanShareAddress
import com.opsdeck.app.vpn.VpnLanShareHelper
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Hotspot sharing, battery, live notification and start on boot. The ports are 0 while the running tunnel shares nothing. */
@Composable
internal fun VpnEverydaySettingsCard(
    settings: VpnSettings,
    onPersistSettings: (VpnSettings, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    lanHttpPort: Int = 0,
    lanSocksPort: Int = 0,
    onCopyProxyAddress: (String) -> Unit = {}
) {
    var lanAddresses by remember { mutableStateOf<List<LanShareAddress>>(emptyList()) }
    var lanRefreshNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(settings.allowLanProxy, lanRefreshNonce) {
        lanAddresses = if (settings.allowLanProxy) {
            withContext(Dispatchers.IO) { VpnLanShareHelper.discoverShareableAddresses() }
        } else {
            emptyList()
        }
    }
    var confirmLanShare by remember { mutableStateOf(false) }
    if (confirmLanShare) {
        ConfirmActionDialog(
            title = stringResource(R.string.vpn_lan_confirm_title),
            message = stringResource(R.string.vpn_lan_confirm_body),
            confirmLabel = stringResource(R.string.vpn_share),
            onConfirm = { onPersistSettings(settings.copy(allowLanProxy = true), true) },
            onDismiss = { confirmLanShare = false }
        )
    }
    AppCard(modifier = modifier) {
        SwitchRow(
            title = stringResource(R.string.vpn_lan_title),
            // The running tunnel keeps its ports until it starts again
            subtitle = stringResource(if (!settings.allowLanProxy && lanHttpPort > 0) R.string.vpn_lan_still_open else R.string.vpn_lan_subtitle),
            checked = settings.allowLanProxy,
            onCheckedChange = { if (it) confirmLanShare = true else onPersistSettings(settings.copy(allowLanProxy = false), true) },
            icon = Icons.Default.Wifi
        )
        if (settings.allowLanProxy) {
            Spacer(Modifier.height(6.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = AppColors.surfaceVariant
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.vpn_lan_addresses), style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
                        IconButton(onClick = { lanRefreshNonce++ }) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.vpn_lan_refresh), tint = AppColors.primary, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (lanHttpPort <= 0) {
                        Text(
                            text = stringResource(R.string.vpn_lan_waits),
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.warning
                        )
                    } else if (lanAddresses.isEmpty()) {
                        Text(
                            text = stringResource(R.string.vpn_lan_none),
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                    } else {
                        lanAddresses.forEach { addr ->
                            val httpEndpoint = "${addr.ip}:$lanHttpPort"
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${stringResource(addr.kind.labelRes)} (${addr.interfaceName})", style = MaterialTheme.typography.labelSmall, color = AppColors.textSecondary)
                                    Text("HTTP $httpEndpoint · SOCKS5 ${addr.ip}:$lanSocksPort", style = MaterialTheme.typography.bodySmall, color = AppColors.textPrimary)
                                }
                                OutlinedButton(
                                    onClick = { onCopyProxyAddress(httpEndpoint) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text(stringResource(R.string.vpn_copy), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.vpn_lan_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textMuted
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SwitchRow(
            title = stringResource(R.string.vpn_lowpower_title),
            subtitle = stringResource(R.string.vpn_lowpower_subtitle),
            checked = settings.lowPowerBatteryMode,
            onCheckedChange = { onPersistSettings(settings.copy(lowPowerBatteryMode = it), true) },
            icon = Icons.Default.BatterySaver,
            iconTint = AppColors.success
        )
        BatteryLimitRow()
        Spacer(Modifier.height(8.dp))
        SwitchRow(
            title = stringResource(R.string.vpn_live_title),
            subtitle = stringResource(R.string.vpn_live_subtitle),
            checked = settings.showLiveMetricsNotification,
            onCheckedChange = { onPersistSettings(settings.copy(showLiveMetricsNotification = it), true) },
            icon = Icons.Default.NotificationsActive
        )
        Spacer(Modifier.height(8.dp))
        SwitchRow(
            title = stringResource(R.string.vpn_boot_title),
            subtitle = stringResource(R.string.vpn_boot_subtitle),
            checked = settings.autoConnectOnBoot,
            onCheckedChange = { onPersistSettings(settings.copy(autoConnectOnBoot = it), false) },
            icon = Icons.Default.Refresh
        )
        Spacer(Modifier.height(8.dp))
        AlwaysOnRow()
    }
}

/** Only the user can turn this on, and Android hides it behind a wheel beside the name of the app. */
@Composable
private fun AlwaysOnRow() {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.vpn_always_on_title), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Text(stringResource(R.string.vpn_always_on_body), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        }
        OutlinedButton(onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                .onFailure { SafeLog.w("VpnSettings", "Android has no VPN page: ${it.message}") }
        }) {
            Text(stringResource(R.string.vpn_battery_limit_open))
        }
    }
}

/** Settings most people never need: how traffic is captured, packet size and the REALITY site test. */
@Composable
internal fun VpnExpertCard(settings: VpnSettings, onPersistSettings: (VpnSettings) -> Unit, onOpenSniTester: () -> Unit) {
    AppCard(contentPadding = PaddingValues(vertical = 16.dp)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.vpn_tunnel_mode), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Spacer(Modifier.height(4.dp))
            SegmentedChoice(
                options = VpnTunnelMode.entries,
                selected = settings.tunnelMode,
                onSelect = { onPersistSettings(settings.copy(tunnelMode = it)) },
                label = { stringResource(it.shortRes) },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(4.dp))
            Text(stringResource(settings.tunnelMode.subtitleRes), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            if (settings.tunnelMode == VpnTunnelMode.TUN_VPN) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.vpn_mtu_title), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
                Spacer(Modifier.height(4.dp))
                SegmentedChoice(
                    options = listOf(1280, 1400, 1500),
                    selected = settings.tunMtu,
                    onSelect = { onPersistSettings(settings.copy(tunMtu = it)) },
                    label = { it.toString() },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.vpn_mtu_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
            }
        }
        NavRow(
            title = stringResource(R.string.vpn_sni_title),
            hint = stringResource(R.string.vpn_sni_hint),
            onClick = onOpenSniTester
        )
    }
}

/** Shown only while Android may restrict the app; the user decides in the system settings. */
@Composable
private fun BatteryLimitRow() {
    val context = LocalContext.current
    val limits = rememberBackgroundLimits()
    if (!limits.isBatteryLimited && !limits.isBackgroundBlocked) return
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.vpn_battery_limit_hint),
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary,
            modifier = Modifier.weight(1f)
        )
        OutlinedButton(onClick = { limits.openSettings(context) }) {
            Text(stringResource(R.string.vpn_battery_limit_open))
        }
    }
}
