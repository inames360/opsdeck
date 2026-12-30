package com.opsdeck.app.ui.vpn

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.SectionTitle
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.ConnectionApps
import com.opsdeck.app.vpn.MainServerUse
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.RouteStandIn
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.TrafficRoute
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.appsOf
import com.opsdeck.app.vpn.routeCountries
import com.opsdeck.app.vpn.routeOf
import com.opsdeck.app.vpn.routeWays
import com.opsdeck.app.vpn.sendsRestDirect
import com.opsdeck.app.vpn.usesTrafficRoutes
import com.opsdeck.app.vpn.withPerAppMode
import com.opsdeck.app.vpn.withRoute
import com.opsdeck.app.vpn.withRoutedApp
import com.opsdeck.app.vpn.withRoutedSite
import com.opsdeck.app.vpn.withTrafficRoutes

@get:StringRes
internal val TrafficKind.titleRes: Int
    get() = when (this) {
        TrafficKind.AI -> R.string.vpn_route_ai
        TrafficKind.HONG_KONG -> R.string.vpn_route_hk
        TrafficKind.CHINA -> R.string.vpn_route_cn
    }

@get:StringRes
private val TrafficKind.hintRes: Int
    get() = when (this) {
        TrafficKind.AI -> R.string.vpn_route_ai_hint
        TrafficKind.HONG_KONG -> R.string.vpn_route_hk_hint
        TrafficKind.CHINA -> R.string.vpn_route_cn_hint
    }

@Composable
private fun targetName(target: String): String = when (target) {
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
        return standIns.map { "${stringResource(it.kind.titleRes)} → ${stringResource(R.string.vpn_route_for_now, targetName(it.via))}" }.joinToString(separator)
    }
    // "Everything else → No VPN" already says it for a kind that goes direct too
    val own = TrafficKind.entries.map { settings.routeOf(it) }
        .filter { it.target.isNotEmpty() && !(settings.sendsRestDirect && it.target == TrafficRoute.DIRECT) }
        .map { it.target to stringResource(it.kind.titleRes) }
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
        val kind = stringResource(
            when (it.kind) {
                TrafficKind.AI -> R.string.vpn_route_ai
                TrafficKind.HONG_KONG -> R.string.vpn_route_hk_traffic
                TrafficKind.CHINA -> R.string.vpn_route_cn_traffic
            }
        )
        when (it.via) {
            TrafficRoute.DIRECT -> stringResource(R.string.vpn_route_stand_in_direct, country, kind)
            TrafficRoute.MAIN_SERVER -> stringResource(R.string.vpn_route_stand_in_main, country, kind)
            else -> stringResource(R.string.vpn_route_stand_in, country, kind, targetName(it.via))
        }
    }
    return (listOfNotNull(down) + standIns).takeIf { it.isNotEmpty() }?.joinToString("\n")
}

/** Which way AI, Hong Kong and China leave. Every way out stays behind the ad blocking of the VPN. */
internal fun LazyListScope.vpnRoutesPageItems(
    uiState: VpnUiState,
    adBlockOn: Boolean,
    selfPackage: String,
    /** Text of [routeTroubleText] while connected. */
    trouble: String?,
    /** Null while it is not known. */
    mainUse: MainServerUse?,
    onChange: (VpnSettings) -> Unit,
    onEdit: (TrafficKind) -> Unit
) {
    val settings = uiState.settings
    item(key = "vpn_routes_switch") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AppCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                SwitchRow(
                    title = stringResource(R.string.vpn_routes_switch),
                    subtitle = stringResource(if (adBlockOn) R.string.vpn_routes_switch_hint else R.string.vpn_routes_switch_hint_no_ads),
                    checked = settings.trafficRoutesEnabled,
                    onCheckedChange = { onChange(settings.withTrafficRoutes(it)) },
                    modifier = Modifier.padding(vertical = 4.dp),
                    titleStyle = MaterialTheme.typography.titleSmall
                )
            }
            if (settings.trafficRoutesEnabled && trouble != null) PageNote(trouble)
            if (settings.trafficRoutesEnabled) RouteNotes(settings, onChange)
        }
    }
    if (!settings.trafficRoutesEnabled) return
    // First, because the other cards only make sense once it is clear what everything else does
    item(key = "vpn_route_rest") { RestCard(settings.restDirect, mainUse) { onChange(settings.copy(restDirect = it)) } }
    val installed = uiState.installedApps.mapTo(HashSet()) { it.packageName }
    TrafficKind.entries.forEach { kind ->
        item(key = "vpn_route_$kind") {
            RouteCard(settings, kind, appCount = settings.appsOf(kind, installed, selfPackage).size, onChange = onChange, onEdit = { onEdit(kind) })
        }
    }
    if (TrafficKind.entries.any { settings.routeOf(it).country != null }) {
        item(key = "vpn_route_only_chosen") {
            AppCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                SwitchRow(
                    title = stringResource(R.string.vpn_route_only_chosen),
                    subtitle = stringResource(
                        when {
                            settings.onlyChosenCountries -> R.string.vpn_route_only_chosen_on_hint
                            settings.restDirect -> R.string.vpn_route_only_chosen_off_direct_hint
                            else -> R.string.vpn_route_only_chosen_off_hint
                        }
                    ),
                    checked = settings.onlyChosenCountries,
                    onCheckedChange = { onChange(settings.copy(onlyChosenCountries = it)) },
                    modifier = Modifier.padding(vertical = 4.dp),
                    titleStyle = MaterialTheme.typography.titleSmall
                )
            }
        }
    }
}

/** Where everything without a route of its own goes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RestCard(isDirect: Boolean, mainUse: MainServerUse?, onChange: (Boolean) -> Unit) {
    AppCard {
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.vpn_route_rest), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Text(
                text = stringResource(R.string.vpn_route_rest_hint),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                listOf(false, true).forEach { direct ->
                    key(direct) {
                        FilterChip(
                            selected = direct == isDirect,
                            onClick = { if (direct != isDirect) onChange(direct) },
                            label = { Text(stringResource(if (direct) R.string.vpn_route_direct else R.string.vpn_route_main_server)) }
                        )
                    }
                }
            }
            // Says what the main server is still for, which nobody can guess once everything else goes without VPN
            val result = if (isDirect) mainServerUseReason(mainUse) ?: stringResource(R.string.vpn_only_rest)
            else stringResource(R.string.vpn_route_rest_main_hint)
            Text(result, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RouteCard(settings: VpnSettings, kind: TrafficKind, appCount: Int, onChange: (VpnSettings) -> Unit, onEdit: () -> Unit) {
    val route = settings.routeOf(kind)
    val countries = settings.routeCountries()
    // While everything else uses the VPN server too, this choice would be the same as "like all other traffic"
    val mainServer = listOf(TrafficRoute.MAIN_SERVER).filter { settings.restDirect || route.target == it }
    val lostCountry = route.country?.takeIf { it !in countries }
    val main = settings.activeProfile
    val hasStandIn = main != null && settings.routeWays(kind, main)?.let { it.options.isNotEmpty() || it.mayGoDirect } == true
    AppCard(contentPadding = PaddingValues(top = 16.dp, bottom = 4.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(stringResource(kind.titleRes), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Text(stringResource(kind.hintRes), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                (listOf("") + mainServer + countries + listOfNotNull(lostCountry) + TrafficRoute.DIRECT).forEach { target ->
                    key(target) {
                        FilterChip(
                            selected = target == route.target,
                            onClick = { if (target != route.target) onChange(settings.withRoute(route.copy(target = target))) },
                            label = { Text(targetName(target)) }
                        )
                    }
                }
            }
            if (route.target.isEmpty()) {
                Text(
                    text = stringResource(R.string.vpn_route_same_now, targetName(if (settings.restDirect) TrafficRoute.DIRECT else TrafficRoute.MAIN_SERVER)),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }
            if (lostCountry != null) {
                Text(
                    text = stringResource(if (hasStandIn) R.string.vpn_route_no_server_stand_in else R.string.vpn_route_no_server, targetName(lostCountry)),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasStandIn) AppColors.textSecondary else AppColors.danger
                )
            }
        }
        if (route.target.isNotEmpty()) {
            NavRow(
                title = stringResource(R.string.vpn_route_edit),
                value = stringResource(R.string.vpn_route_counts, appCount, route.sites.size),
                onClick = onEdit
            )
        }
    }
}

/** The user's own sites and the apps of one kind. */
internal fun LazyListScope.vpnRouteEditPageItems(
    uiState: VpnUiState,
    kind: TrafficKind,
    state: VpnAppsPageState,
    selfPackage: String,
    onChange: (VpnSettings) -> Unit
) {
    val settings = uiState.settings
    item(key = "vpn_route_sites_$kind") { RouteSites(settings, kind, onChange) }
    val chosen = settings.appsOf(kind, uiState.installedApps.mapTo(HashSet()) { it.packageName }, selfPackage)
    item(key = "vpn_route_search") {
        Column(Modifier.padding(top = 8.dp, bottom = 8.dp)) {
            SectionTitle(stringResource(R.string.vpn_apps_chosen, chosen.size))
            AppSearch(state)
        }
    }
    if (uiState.isLoadingApps) {
        item(key = "vpn_route_loading") { AppsLoading() }
        return
    }
    val shown = shownApps(uiState.installedApps, state, chosen).sortedByDescending { it.packageName in state.onTop }
    if (shown.isEmpty()) {
        item(key = "vpn_route_empty") { NoAppShown(state) }
        return
    }
    itemsIndexed(items = shown, key = { _, app -> "route_${app.packageName}" }, contentType = { _, _ -> "app" }) { index, app ->
        AppRow(
            app = app,
            isChosen = app.packageName in chosen,
            onToggle = { onChange(settings.withRoutedApp(kind, app.packageName, it)) },
            modifier = Modifier.clip(groupedRowShape(index, shown.size))
        )
    }
}

@Composable
private fun RouteSites(settings: VpnSettings, kind: TrafficKind, onChange: (VpnSettings) -> Unit) {
    var typed by rememberSaveable(kind) { mutableStateOf("") }
    val site = AdBlockListManager.normalizeCustomDomain(typed)
    val route = settings.routeOf(kind)
    AppCard(contentPadding = PaddingValues(vertical = 16.dp)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.vpn_route_sites), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Text(stringResource(R.string.vpn_route_sites_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("example.com") },
                    isError = typed.isNotBlank() && site == null
                )
                TextButton(
                    enabled = site != null,
                    onClick = {
                        if (site != null) onChange(settings.withRoutedSite(kind, site))
                        typed = ""
                    }
                ) { Text(stringResource(R.string.adb_add)) }
            }
        }
        route.sites.forEach { own ->
            key(own) {
                RemovableRow(
                    title = own,
                    hint = targetName(route.target),
                    removeLabel = stringResource(R.string.adb_remove_site, own),
                    onRemove = { onChange(settings.withRoute(route.copy(sites = route.sites - own))) }
                )
            }
        }
    }
}
