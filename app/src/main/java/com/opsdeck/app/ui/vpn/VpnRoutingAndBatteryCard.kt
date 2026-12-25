package com.opsdeck.app.ui.vpn

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.components.SegmentedChoice
import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.FilterChip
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
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.LanShareAddress
import com.opsdeck.app.vpn.VpnLanShareHelper
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VpnRoutingAndBatteryCard(
    settings: VpnSettings,
    onPersistSettings: (VpnSettings, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    lanHttpPort: Int = 10809,
    lanSocksPort: Int = 10808,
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
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Route, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.vpn_routing_title), style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VpnRoutingMode.entries.forEach { mode ->
                FilterChip(
                    selected = settings.defaultRoutingMode == mode,
                    onClick = { onPersistSettings(settings.copy(defaultRoutingMode = mode), true) },
                    label = {
                        Text(
                            text = stringResource(mode.shortRes),
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(stringResource(settings.defaultRoutingMode.subtitleRes), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        if (settings.defaultRoutingMode.bypassesLan) {
            val builtInCodes = settings.defaultRoutingMode.builtInGeoIpCountries.toSet()
            val extraCodes = settings.bypassGeoIpCountries.toSet()
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.vpn_geoip_title), style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
            Spacer(Modifier.height(4.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                XrayConfigBuilder.SUPPORTED_GEOIP_BYPASS_COUNTRIES.forEach { (code, _) ->
                    val isBuiltIn = code in builtInCodes
                    val isSelected = isBuiltIn || code in extraCodes
                    FilterChip(
                        selected = isSelected,
                        enabled = !isBuiltIn,
                        onClick = {
                            val next = if (code in extraCodes) {
                                settings.bypassGeoIpCountries - code
                            } else {
                                XrayConfigBuilder.normalizeGeoIpBypassCountries(settings.bypassGeoIpCountries + code)
                            }
                            onPersistSettings(settings.copy(bypassGeoIpCountries = next), true)
                        },
                        label = {
                            Text(
                                text = if (isBuiltIn) "$code ✓" else code,
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                    )
                }
            }
            Text(
                text = stringResource(R.string.vpn_geoip_hint),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.vpn_tunnel_mode), style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
        Spacer(Modifier.height(4.dp))
        SegmentedChoice(
            options = VpnTunnelMode.entries,
            selected = settings.tunnelMode,
            onSelect = { onPersistSettings(settings.copy(tunnelMode = it), true) },
            label = { stringResource(it.shortRes) },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(4.dp))
        Text(stringResource(settings.tunnelMode.subtitleRes), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        if (settings.tunnelMode == VpnTunnelMode.TUN_VPN) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("TUN MTU", style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
                SegmentedChoice(
                    options = listOf(1280, 1400, 1500),
                    selected = settings.tunMtu,
                    onSelect = { onPersistSettings(settings.copy(tunMtu = it), true) },
                    label = { it.toString() }
                )
            }
            Text(
                text = stringResource(R.string.vpn_mtu_hint),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
        }
        Spacer(Modifier.height(10.dp))
        SwitchRow(
            title = stringResource(R.string.vpn_lan_title),
            subtitle = stringResource(R.string.vpn_lan_subtitle, lanHttpPort, lanSocksPort),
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
                    if (lanAddresses.isEmpty()) {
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
    }
}

/** Shown only while Android may restrict the app; the user decides in the system settings. */
@Composable
private fun BatteryLimitRow() {
    val context = LocalContext.current
    var isRestricted by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        isRestricted = power?.isIgnoringBatteryOptimizations(context.packageName) == false
        onPauseOrDispose { }
    }
    if (!isRestricted) return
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
        OutlinedButton(
            onClick = {
                // Some phones have no such page
                runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    .recoverCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        )
                    }
            }
        ) {
            Text(stringResource(R.string.vpn_battery_limit_open))
        }
    }
}
