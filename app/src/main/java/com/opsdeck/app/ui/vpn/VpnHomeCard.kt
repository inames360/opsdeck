package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.AdBlockDomainInspector
import com.opsdeck.app.vpn.ConnectionLog
import com.opsdeck.app.vpn.MainServerUse
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.RouteStandIn
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.VpnPlace
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnServerChooser
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.activePlace
import com.opsdeck.app.vpn.hasUsualRoutes
import com.opsdeck.app.vpn.info
import com.opsdeck.app.vpn.knownMainServerUse
import com.opsdeck.app.vpn.sendsRestDirect

/** The four everyday settings with their current value, and the way to everything else. */
@Composable
internal fun VpnHomeCard(
    settings: VpnSettings,
    /** Server in use, or the one that would connect. */
    server: VpnProfile?,
    isAdsOnly: Boolean,
    isConnected: Boolean,
    /** Countries of the routes that have no connection now. */
    routesDown: List<String>,
    standIns: List<RouteStandIn>,
    /** Blocked domains of the running tunnel, 0 while nothing runs. */
    activeRuleCount: Int,
    onOpenTraffic: () -> Unit,
    onOpen: (VpnPage) -> Unit,
    onToggleAdBlock: (Boolean) -> Unit,
    onChoosePlace: (VpnPlace) -> Unit,
    onKeepPlace: (VpnPlace?) -> Unit,
    onAutomaticRoutes: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        VpnBackgroundNotice()
        // Ads only sends everything direct, wherever the user is
        if (!isAdsOnly) VpnPlaceCard(settings, onChoosePlace, onKeepPlace, onAutomaticRoutes)
        AppCard(contentPadding = PaddingValues(vertical = 4.dp)) {
            NavRow(
                title = stringResource(R.string.vpn_page_server),
                value = if (isAdsOnly) stringResource(R.string.vpn_home_not_used) else serverValue(settings, server, isConnected),
                hint = if (isAdsOnly) "" else mainServerUseText(settings.knownMainServerUse(server, isConnected)).orEmpty(),
                icon = Icons.Default.Public,
                onClick = { onOpen(VpnPage.SERVER) }
            )
            NavRow(
                title = stringResource(R.string.vpn_traffic_title),
                value = if (isAdsOnly) stringResource(R.string.vpn_home_not_used) else trafficValue(settings, server),
                icon = Icons.Default.Route,
                onClick = onOpenTraffic
            )
            NavRow(
                title = stringResource(R.string.vpn_page_routes),
                value = when {
                    isAdsOnly -> stringResource(R.string.vpn_home_not_used)
                    isConnected && routesDown.isNotEmpty() -> routesDownText(routesDown)
                    else -> routesValue(settings, if (isConnected) standIns else emptyList())
                },
                hint = if (isAdsOnly) "" else routesHint(settings),
                icon = Icons.AutoMirrored.Filled.CallSplit,
                // Each way out has its own line, and one that does not work as chosen must not look like the others
                valueMaxLines = 4,
                valueColor = if (!isAdsOnly && isConnected && (routesDown.isNotEmpty() || standIns.isNotEmpty())) AppColors.warning else AppColors.textPrimary,
                onClick = { onOpen(VpnPage.ROUTES) }
            )
            NavRow(
                title = stringResource(R.string.vpn_page_apps),
                value = appsValue(settings, isAdsOnly),
                icon = Icons.Default.Apps,
                onClick = { onOpen(VpnPage.APPS) }
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val adBlockLabel = stringResource(R.string.vpn_page_adblock)
                NavRow(
                    title = adBlockLabel,
                    value = adBlockValue(settings, server, isAdsOnly, activeRuleCount),
                    icon = Icons.Default.Block,
                    showChevron = isAdsOnly,
                    onClick = { onOpen(VpnPage.ADBLOCK) },
                    modifier = Modifier.weight(1f)
                )
                // Ads only always blocks, so there is nothing to switch
                if (!isAdsOnly) {
                    Switch(
                        checked = settings.adBlockEnabled,
                        onCheckedChange = onToggleAdBlock,
                        modifier = Modifier.padding(end = 16.dp).semantics { contentDescription = adBlockLabel }
                    )
                }
            }
        }
        AppCard(contentPadding = PaddingValues(vertical = 4.dp)) {
            ConnectionLogRow(onOpen = { onOpen(VpnPage.CONNECTIONS) })
            NavRow(
                title = stringResource(R.string.vpn_page_more),
                hint = stringResource(R.string.vpn_home_more_hint),
                icon = Icons.Default.Tune,
                onClick = { onOpen(VpnPage.MORE) }
            )
        }
    }
}

@Composable
private fun ConnectionLogRow(onOpen: () -> Unit) {
    val context = LocalContext.current
    val isOn = rememberConnectionLogOn()
    val title = stringResource(R.string.vpn_log_title)
    Row(verticalAlignment = Alignment.CenterVertically) {
        NavRow(
            title = title, hint = stringResource(R.string.vpn_log_row_hint), icon = Icons.AutoMirrored.Filled.ListAlt,
            showChevron = false, onClick = onOpen, modifier = Modifier.weight(1f)
        )
        Switch(
            checked = isOn,
            onCheckedChange = { ConnectionLog.setOn(context, it) },
            modifier = Modifier.padding(end = 16.dp).semantics { contentDescription = title }
        )
    }
}

/** Whether there is anything to do on the page for the routes. */
@Composable
private fun routesHint(settings: VpnSettings): String {
    val place = settings.activePlace ?: return ""
    return stringResource(if (settings.hasUsualRoutes(place)) R.string.vpn_routes_row_auto else R.string.vpn_routes_row_changed)
}

@Composable
private fun serverValue(settings: VpnSettings, server: VpnProfile?, isConnected: Boolean): String {
    if (server == null) return stringResource(R.string.vpn_add_server)
    // Before connecting, the rule has not picked a server yet, so none is named
    if (!isConnected) return automaticChoice(settings) ?: server.name
    return when (VpnServerChooser.of(settings.switchRule)) {
        VpnServerChooser.USER -> server.name
        VpnServerChooser.FASTEST -> stringResource(R.string.vpn_home_fastest, server.name)
        VpnServerChooser.COUNTRY -> {
            val country = settings.preferredCountryCode.trim()
            when {
                country.isEmpty() -> server.name
                VpnServerSwitchEngine.inferCountryCode(server).equals(country, ignoreCase = true) ->
                    stringResource(R.string.vpn_home_fastest_in, countryName(country), server.name)
                else -> stringResource(R.string.vpn_home_not_in, server.name, countryName(country))
            }
        }
    }
}

/** "Fastest server" or "Fastest in Japan"; null when the user chooses the server. */
@Composable
internal fun automaticChoice(settings: VpnSettings): String? = when (VpnServerChooser.of(settings.switchRule)) {
    VpnServerChooser.USER -> null
    VpnServerChooser.FASTEST -> stringResource(R.string.vpn_auto_fastest)
    VpnServerChooser.COUNTRY -> settings.preferredCountryCode.trim().takeIf { it.isNotEmpty() }
        ?.let { stringResource(R.string.vpn_auto_fastest_in, countryName(it)) }
}

/** "Only a backup for AI now", or null while everything uses the main server or it is not known yet. */
@Composable
internal fun mainServerUseText(use: MainServerUse?): String? = when (use) {
    null, MainServerUse.Everything -> null
    is MainServerUse.Only -> stringResource(R.string.vpn_main_some, kindNames(use.kinds))
    MainServerUse.BackupForAi -> stringResource(R.string.vpn_main_backup)
    MainServerUse.Unused -> stringResource(R.string.vpn_main_unused)
}

/** The same with the reason. */
@Composable
internal fun mainServerUseReason(use: MainServerUse?): String? = when (use) {
    null, MainServerUse.Everything -> null
    is MainServerUse.Only -> stringResource(R.string.vpn_main_some_why, kindNames(use.kinds))
    MainServerUse.BackupForAi -> stringResource(R.string.vpn_main_backup_why)
    MainServerUse.Unused -> stringResource(R.string.vpn_main_unused_why)
}

@Composable
private fun kindNames(kinds: List<TrafficKind>): String = kinds.map { stringResource(it.info.titleRes) }.joinToString(" / ")

@Composable
private fun trafficValue(settings: VpnSettings, server: VpnProfile?): String {
    if (settings.sendsRestDirect) return stringResource(R.string.vpn_traffic_routes_only)
    val mode = settings.effectiveRoutingMode(server)
    val extra = if (!mode.bypassesLan) emptyList()
    else XrayConfigBuilder.normalizeGeoIpBypassCountries(settings.bypassGeoIpCountries).filter { it !in mode.builtInGeoIpCountries }
    val title = stringResource(mode.titleRes)
    return if (extra.isEmpty()) title else "$title + ${extra.joinToString(", ")}"
}

@Composable
private fun appsValue(settings: VpnSettings, isAdsOnly: Boolean): String {
    val count = settings.selectedAppPackages.size
    return when {
        !isAdsOnly && settings.tunnelMode == VpnTunnelMode.PROXY_ONLY -> stringResource(R.string.vpn_local_proxy)
        isAdsOnly && settings.effectiveAdBlockOnlyAllApps -> stringResource(R.string.vpn_apps_all)
        settings.perAppMode == PerAppProxyMode.ALL_APPS -> stringResource(R.string.vpn_apps_all)
        settings.perAppMode == PerAppProxyMode.BYPASS_SELECTED -> stringResource(R.string.vpn_apps_bypass, count)
        else -> stringResource(R.string.vpn_apps_only, count)
    }
}

@Composable
private fun adBlockValue(settings: VpnSettings, server: VpnProfile?, isAdsOnly: Boolean, activeRuleCount: Int): String {
    val isOn = isAdsOnly || settings.effectiveAdBlock(server)
    val state = when {
        isOn && activeRuleCount > 0 -> stringResource(R.string.vpn_home_ads_on, AdBlockDomainInspector.formatCompactRuleCount(activeRuleCount))
        isOn -> stringResource(R.string.vpn_on)
        else -> stringResource(R.string.vpn_off)
    }
    // A server can have its own ad setting, which wins over the switch
    return if (!isAdsOnly && server != null && isOn != settings.adBlockEnabled) stringResource(R.string.vpn_home_ads_by_server, state, server.name) else state
}
