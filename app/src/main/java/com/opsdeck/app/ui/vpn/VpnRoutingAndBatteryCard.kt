package com.opsdeck.app.ui.vpn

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
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.AppCard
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
    AppCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Route, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
            Text("Routing & battery", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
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
                            text = mode.shortLabel,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(settings.defaultRoutingMode.subtitle, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        if (settings.defaultRoutingMode.bypassesLan) {
            val builtInCodes = settings.defaultRoutingMode.builtInGeoIpCountries.toSet()
            val extraCodes = settings.bypassGeoIpCountries.toSet()
            Spacer(Modifier.height(8.dp))
            Text("GeoIP Direct Bypass (geoip.dat)", style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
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
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                    )
                }
            }
            Text(
                text = "Selected regions go direct via geoip.dat; Google & AI remain proxied.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
        }
        Spacer(Modifier.height(10.dp))
        Text("Tunnel Mode", style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
        Spacer(Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VpnTunnelMode.entries.forEach { tMode ->
                FilterChip(
                    selected = settings.tunnelMode == tMode,
                    onClick = { onPersistSettings(settings.copy(tunnelMode = tMode), true) },
                    label = { Text(tMode.shortLabel, fontSize = 11.sp, maxLines = 1) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Text(settings.tunnelMode.subtitle, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        if (settings.tunnelMode == VpnTunnelMode.TUN_VPN) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("TUN MTU", style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1280, 1400, 1500).forEach { mtuVal ->
                        FilterChip(
                            selected = settings.tunMtu == mtuVal,
                            onClick = { onPersistSettings(settings.copy(tunMtu = mtuVal), true) },
                            label = { Text("$mtuVal", fontSize = 11.sp) }
                        )
                    }
                }
            }
            Text(
                text = "1400 recommended for cellular & VLESS; try 1280 if downloads stall",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = settings.allowLanProxy,
                    role = Role.Switch,
                    onValueChange = { onPersistSettings(settings.copy(allowLanProxy = it), true) }
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Wifi, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
                Column {
                    Text("Share VPN to Hotspot / LAN", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text("Expose HTTP :$lanHttpPort & SOCKS5 :$lanSocksPort to tethered devices", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
            }
            Switch(checked = settings.allowLanProxy, onCheckedChange = null)
        }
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
                        Text("Proxy addresses", style = MaterialTheme.typography.labelMedium, color = AppColors.textPrimary)
                        IconButton(onClick = { lanRefreshNonce++ }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh LAN addresses", tint = AppColors.primary, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (lanAddresses.isEmpty()) {
                        Text(
                            text = "No hotspot, USB tether, or LAN IPv4 detected. Turn on Wi-Fi hotspot or connect to Wi-Fi, then tap Refresh.",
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
                                    Text("${addr.kind.label} (${addr.interfaceName})", style = MaterialTheme.typography.labelSmall, color = AppColors.textSecondary)
                                    Text("HTTP $httpEndpoint · SOCKS5 ${addr.ip}:$lanSocksPort", style = MaterialTheme.typography.bodySmall, color = AppColors.textPrimary)
                                }
                                OutlinedButton(
                                    onClick = { onCopyProxyAddress(httpEndpoint) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text("Copy", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                    Text(
                        text = "Enter the HTTP address as manual proxy on the client device (no password). Use only on trusted hotspot/LAN networks; unrooted Android requires manual proxy setup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textMuted
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth().toggleable(value = settings.lowPowerBatteryMode, role = Role.Switch, onValueChange = { onPersistSettings(settings.copy(lowPowerBatteryMode = it), true) }), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.BatterySaver, contentDescription = null, tint = AppColors.success, modifier = Modifier.size(18.dp))
                Column {
                    Text("Low-Power Always-On Mode", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text("Minimal logging, lean socket timeouts & zero wakelocks", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
            }
            Switch(checked = settings.lowPowerBatteryMode, onCheckedChange = null)
        }
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth().toggleable(value = settings.showLiveMetricsNotification, role = Role.Switch, onValueChange = { onPersistSettings(settings.copy(showLiveMetricsNotification = it), true) }), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
                Column {
                    Text("Top-Bar Live Metrics Notification", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text("Shows Proxy vs Direct speeds (pauses when screen is off)", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
            }
            Switch(checked = settings.showLiveMetricsNotification, onCheckedChange = null)
        }
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth().toggleable(value = settings.autoConnectOnBoot, role = Role.Switch, onValueChange = { onPersistSettings(settings.copy(autoConnectOnBoot = it), false) }), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Refresh, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
                Column {
                    Text("Auto-Connect on Boot", style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
                    Text("Reconnect Xray VPN automatically after phone reboot", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
            }
            Switch(checked = settings.autoConnectOnBoot, onCheckedChange = null)
        }
    }
}
