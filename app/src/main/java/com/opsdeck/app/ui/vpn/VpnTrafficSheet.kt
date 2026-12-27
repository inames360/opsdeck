package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppBottomSheet
import com.opsdeck.app.ui.components.ChoiceRow
import com.opsdeck.app.ui.components.SheetHeader
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.sendsRestDirect

/** Which traffic uses the VPN. A choice is saved at once; a running tunnel takes it over with the button. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VpnTrafficSheet(
    settings: VpnSettings,
    /** Server in use, if it has a traffic setting of its own that wins over this one. */
    overridingServer: VpnProfile?,
    needsReconnect: Boolean,
    onChange: (VpnSettings) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit
) {
    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(title = stringResource(R.string.vpn_traffic_title), onClose = onDismiss)
        Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (settings.sendsRestDirect) {
                Text(
                    text = stringResource(R.string.vpn_traffic_rest_direct),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.warning,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                )
            }
            val ownMode = overridingServer?.routingModeOverride
            if (ownMode != null) {
                Text(
                    text = stringResource(R.string.vpn_traffic_overridden, overridingServer.name, stringResource(ownMode.titleRes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.warning,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                )
            }
            Column(Modifier.selectableGroup()) {
                VpnRoutingMode.entries.forEach { mode ->
                    ChoiceRow(
                        title = stringResource(mode.titleRes),
                        subtitle = stringResource(mode.hintRes),
                        selected = settings.defaultRoutingMode == mode,
                        onSelect = { if (mode != settings.defaultRoutingMode) onChange(settings.copy(defaultRoutingMode = mode)) }
                    )
                }
            }
            if (settings.defaultRoutingMode.bypassesLan) {
                val builtIn = settings.defaultRoutingMode.builtInGeoIpCountries.toSet()
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.vpn_geoip_title), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
                    Text(stringResource(R.string.vpn_geoip_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        XrayConfigBuilder.SUPPORTED_GEOIP_BYPASS_COUNTRIES.filter { (code, _) -> code !in builtIn }.forEach { (code, _) ->
                            val isOn = code in settings.bypassGeoIpCountries
                            FilterChip(
                                selected = isOn,
                                onClick = {
                                    val next = if (isOn) settings.bypassGeoIpCountries - code
                                    else XrayConfigBuilder.normalizeGeoIpBypassCountries(settings.bypassGeoIpCountries + code)
                                    onChange(settings.copy(bypassGeoIpCountries = next))
                                },
                                label = { Text(countryName(code)) }
                            )
                        }
                    }
                }
            }
        }
        Button(
            onClick = {
                if (needsReconnect) onApply()
                onDismiss()
            },
            modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp)
        ) {
            Text(stringResource(if (needsReconnect) R.string.vpn_apply_reconnect else R.string.vpn_done))
        }
    }
}
