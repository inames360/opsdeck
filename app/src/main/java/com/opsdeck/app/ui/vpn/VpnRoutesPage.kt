package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.ConnectionApps
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.RouteStandIn
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.TrafficRoute
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.activePlace
import com.opsdeck.app.vpn.chosenTarget
import com.opsdeck.app.vpn.hasUsualRoutes
import com.opsdeck.app.vpn.info
import com.opsdeck.app.vpn.isChangedByUser
import com.opsdeck.app.vpn.routeOf
import com.opsdeck.app.vpn.routedSites
import com.opsdeck.app.vpn.sendsRestDirect
import com.opsdeck.app.vpn.usesTrafficRoutes
import com.opsdeck.app.vpn.withPerAppMode
import com.opsdeck.app.vpn.withTrafficRoutes

@Composable
internal fun targetName(target: String): String = when (target) {
    "" -> stringResource(R.string.vpn_route_same)
    TrafficRoute.DIRECT -> stringResource(R.string.vpn_route_direct)
    TrafficRoute.MAIN_SERVER -> stringResource(R.string.vpn_route_main_server)
    // The system name is too long for a chip
    "HK" -> stringResource(R.string.vpn_route_hk)
    else -> countryName(target)
}

/**
 * "AI → Japan", then "Hong Kong / China → No VPN", or Off: what leaves the same way shares one line.
 * While something stands in, only that: "AI → Singapore (for now)".
 */
@Composable
internal fun routesValue(settings: VpnSettings, standIns: List<RouteStandIn> = emptyList(), separator: String = "\n"): String {
    if (!settings.usesTrafficRoutes) return stringResource(R.string.vpn_off)
    if (standIns.isNotEmpty()) {
        return standIns.map { "${stringResource(it.kind.info.titleRes)} → ${stringResource(R.string.vpn_route_for_now, targetName(it.via))}" }.joinToString(separator)
    }
    // "Everything else → No VPN" already says it for a kind that goes direct too
    val own = TrafficKind.entries.map { settings.routeOf(it) }
        .filter { it.target.isNotEmpty() && !(settings.sendsRestDirect && it.target == TrafficRoute.DIRECT) }
        .map { it.target to stringResource(it.kind.info.titleRes) }
    val rest = if (settings.sendsRestDirect) listOf(TrafficRoute.DIRECT to stringResource(R.string.vpn_route_rest)) else emptyList()
    return (own + rest).groupBy({ it.first }, { it.second })
        .map { (target, names) -> "${names.joinToString(" / ")} → ${targetName(target)}" }
        .joinToString(separator)
}

@Composable
internal fun routesDownText(countries: List<String>): String =
    stringResource(R.string.vpn_routes_down, countries.map { targetName(it) }.joinToString(", "))

/** What does not work now and what stands in for it, or null when every route is as chosen. */
@Composable
internal fun routeTroubleText(status: VpnRuntimeSnapshot): String? {
    val down = status.routesDown.takeIf { it.isNotEmpty() }?.let { routesDownText(it) }
    val standIns = status.standIns.map {
        val country = targetName(it.country)
        val kind = stringResource(it.kind.info.trafficRes)
        when (it.via) {
            TrafficRoute.DIRECT -> stringResource(R.string.vpn_route_stand_in_direct, country, kind)
            TrafficRoute.MAIN_SERVER -> stringResource(R.string.vpn_route_stand_in_main, country, kind)
            else -> stringResource(R.string.vpn_route_stand_in, country, kind, targetName(it.via))
        }
    }
    return (listOfNotNull(down) + standIns).takeIf { it.isNotEmpty() }?.joinToString("\n")
}

/** Automatic or changed, then one row for each kind of traffic. A row opens [vpnRouteEditPageItems]. */
internal fun LazyListScope.vpnRoutesPageItems(
    settings: VpnSettings,
    /** Text of [routeTroubleText] while connected. */
    trouble: String?,
    /** Empty while not connected. */
    standIns: List<RouteStandIn>,
    onChange: (VpnSettings) -> Unit,
    onAutomatic: () -> Unit,
    onEdit: (TrafficKind?) -> Unit,
    onWrongSite: () -> Unit
) {
    val isOn = settings.trafficRoutesEnabled
    item(key = "vpn_routes_status") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RoutesStatusCard(settings, onAutomatic)
            if (isOn && trouble != null) PageNote(trouble)
            if (isOn) RouteNotes(settings, onChange)
        }
    }
    if (isOn) item(key = "vpn_routes_kinds") {
        AppCard(contentPadding = PaddingValues(vertical = 4.dp)) {
            (TrafficKind.entries + null).forEach { kind ->
                key(kind) { RouteRow(settings, kind, standIns.find { it.kind == kind }, onClick = { onEdit(kind) }) }
            }
        }
    }
    if (isOn) item(key = "vpn_routes_site") {
        val count = settings.routedSites.size
        AppCard(contentPadding = PaddingValues(0.dp)) {
            NavRow(
                title = stringResource(R.string.vpn_site_title),
                hint = if (count == 0) stringResource(R.string.vpn_site_row_hint) else stringResource(R.string.vpn_site_row_count, count),
                onClick = onWrongSite
            )
        }
    }
    item(key = "vpn_routes_more") { RoutesMoreCard(settings, onChange) }
    if (isOn) item(key = "vpn_routes_how") {
        Text(
            text = stringResource(R.string.vpn_routes_how),
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

/** Says first whether there is anything to do here. */
@Composable
private fun RoutesStatusCard(settings: VpnSettings, onAutomatic: () -> Unit) {
    val place = settings.activePlace
    val placeName = place?.let { stringResource(it.titleRes) }.orEmpty()
    val isAutomatic = place != null && settings.hasUsualRoutes(place)
    val (title, hint) = when {
        !settings.trafficRoutesEnabled -> stringResource(R.string.vpn_routes_off) to stringResource(R.string.vpn_routes_off_hint)
        place == null -> stringResource(R.string.vpn_routes_own) to stringResource(R.string.vpn_routes_own_hint)
        isAutomatic -> stringResource(R.string.vpn_place_auto) to stringResource(R.string.vpn_routes_auto_hint, placeName)
        else -> stringResource(R.string.vpn_routes_changed) to stringResource(R.string.vpn_routes_changed_hint, placeName)
    }
    AppCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isAutomatic) AutomaticLabel() else Text(title, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            if (place != null && !isAutomatic) {
                Button(onClick = onAutomatic, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.vpn_routes_back_to_auto)) }
            }
        }
    }
}

/** "Fully automatic" with a tick, on the place card and here. */
@Composable
internal fun AutomaticLabel() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AppColors.success, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.vpn_place_auto), style = MaterialTheme.typography.titleSmall, color = AppColors.success)
    }
}

/** The name of [kind] on a page; null is everything else. */
@Composable
internal fun kindTitle(kind: TrafficKind?): String = stringResource(kind?.info?.titleRes ?: R.string.vpn_route_rest)

@Composable
private fun RouteRow(settings: VpnSettings, kind: TrafficKind?, standIn: RouteStandIn?, onClick: () -> Unit) {
    val way = if (standIn == null) targetName(settings.chosenTarget(kind)) else stringResource(R.string.vpn_route_for_now, targetName(standIn.via))
    NavRow(
        title = kindTitle(kind),
        hint = stringResource(kind?.info?.hintRes ?: R.string.vpn_route_rest_hint),
        onClick = onClick,
        trailing = {
            Column(Modifier.widthIn(max = 130.dp), horizontalAlignment = Alignment.End) {
                Text(way, style = MaterialTheme.typography.titleSmall, color = if (standIn == null) AppColors.primary else AppColors.warning, textAlign = TextAlign.End)
                if (settings.isChangedByUser(kind)) {
                    Text(stringResource(R.string.vpn_route_changed), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
            }
        }
    )
}

/** What hardly anybody needs, so it stands below the routes. */
@Composable
private fun RoutesMoreCard(settings: VpnSettings, onChange: (VpnSettings) -> Unit) {
    AppCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
        Column {
            if (settings.trafficRoutesEnabled && TrafficKind.entries.any { settings.routeOf(it).country != null }) {
                SwitchRow(
                    title = stringResource(R.string.vpn_route_only_chosen),
                    subtitle = stringResource(if (settings.onlyChosenCountries) R.string.vpn_route_only_chosen_on_hint else R.string.vpn_route_only_chosen_off_hint),
                    checked = settings.onlyChosenCountries,
                    onCheckedChange = { onChange(settings.copy(onlyChosenCountries = it)) },
                    modifier = Modifier.padding(vertical = 4.dp),
                    titleStyle = MaterialTheme.typography.titleSmall
                )
            }
            SwitchRow(
                title = stringResource(R.string.vpn_routes_switch),
                subtitle = stringResource(R.string.vpn_routes_switch_hint),
                checked = settings.trafficRoutesEnabled,
                onCheckedChange = { onChange(settings.withTrafficRoutes(it)) },
                modifier = Modifier.padding(vertical = 4.dp),
                titleStyle = MaterialTheme.typography.titleSmall
            )
        }
    }
}

@Composable
private fun RouteNotes(settings: VpnSettings, onChange: (VpnSettings) -> Unit) {
    when {
        settings.tunnelMode == VpnTunnelMode.PROXY_ONLY -> PageNote(stringResource(R.string.vpn_routes_note_proxy))
        settings.perAppMode != PerAppProxyMode.ALL_APPS -> Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { PageNote(stringResource(R.string.vpn_routes_note_apps)) }
            TextButton(onClick = { onChange(settings.withPerAppMode(PerAppProxyMode.ALL_APPS)) }) { Text(stringResource(R.string.vpn_routes_use_all_apps)) }
        }
        !ConnectionApps.isSupported -> PageNote(stringResource(R.string.vpn_routes_note_android))
    }
    val untagged = VpnServerSwitchEngine.untaggedProfiles(settings.profiles)
    if (untagged.isNotEmpty()) PageNote(stringResource(R.string.vpn_routes_note_untagged, untagged.joinToString(", ") { it.name }))
}
