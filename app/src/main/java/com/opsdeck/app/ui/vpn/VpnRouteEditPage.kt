package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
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
import com.opsdeck.app.ui.components.ChoiceRow
import com.opsdeck.app.ui.components.SectionTitle
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.MainServerUse
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.TrafficRoute
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.appsOf
import com.opsdeck.app.vpn.automaticTarget
import com.opsdeck.app.vpn.chosenTarget
import com.opsdeck.app.vpn.info
import com.opsdeck.app.vpn.routeChoices
import com.opsdeck.app.vpn.routeCountries
import com.opsdeck.app.vpn.routeOf
import com.opsdeck.app.vpn.routeWays
import com.opsdeck.app.vpn.withChosenRoute
import com.opsdeck.app.vpn.withRoute
import com.opsdeck.app.vpn.withRoutedApp
import com.opsdeck.app.vpn.withRoutedSite

/** One question for one kind of traffic: which way? Below it the apps and sites that count as this kind. */
internal fun LazyListScope.vpnRouteEditPageItems(
    uiState: VpnUiState,
    /** Null is everything else, which has no apps and sites of its own. */
    kind: TrafficKind?,
    state: VpnAppsPageState,
    selfPackage: String,
    /** Null while it is not known. */
    mainUse: MainServerUse?,
    onChange: (VpnSettings) -> Unit
) {
    val settings = uiState.settings
    item(key = "vpn_route_way_$kind") { RouteChoiceCard(settings, kind, mainUse, onChange) }
    if (kind == null) return
    item(key = "vpn_route_sites_$kind") { RouteSites(settings, kind, onChange) }
    val chosen = settings.appsOf(kind, uiState.installedApps.mapTo(HashSet()) { it.packageName }, selfPackage)
    item(key = "vpn_route_search") {
        Column(Modifier.padding(top = 8.dp, bottom = 8.dp)) {
            SectionTitle(stringResource(R.string.vpn_apps_chosen, chosen.size))
            Text(
                text = stringResource(R.string.vpn_route_apps_hint, stringResource(kind.info.titleRes)),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp)
            )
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
private fun RouteChoiceCard(settings: VpnSettings, kind: TrafficKind?, mainUse: MainServerUse?, onChange: (VpnSettings) -> Unit) {
    val chosen = settings.chosenTarget(kind)
    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppCard(contentPadding = PaddingValues(top = 16.dp, bottom = 4.dp)) {
            Column {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                    Text(stringResource(R.string.vpn_route_which, kindTitle(kind)), style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                    Text(stringResource(kind?.info?.hintRes ?: R.string.vpn_route_rest_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
                Column(Modifier.selectableGroup()) {
                    settings.routeChoices(kind).forEach { target ->
                        key(target) {
                            ChoiceRow(
                                title = targetName(target),
                                subtitle = choiceHint(settings, kind, target),
                                selected = target == chosen,
                                onSelect = { if (target != chosen) onChange(settings.withChosenRoute(kind, target)) }
                            )
                        }
                    }
                }
            }
        }
        val lostCountry = kind?.let { settings.routeOf(it).country }?.takeIf { it !in settings.routeCountries() }
        if (kind != null && lostCountry != null && !settings.hasBackup(kind)) PageNote(stringResource(R.string.vpn_route_no_server, targetName(lostCountry)))
        backupText(settings, kind, mainUse)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary, modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

/** "Used automatically · JP Osaka": whether the app would choose it, and the servers behind it. */
@Composable
private fun choiceHint(settings: VpnSettings, kind: TrafficKind?, target: String): String {
    val servers = when (target) {
        TrafficRoute.DIRECT -> stringResource(R.string.vpn_route_direct_hint)
        TrafficRoute.MAIN_SERVER -> settings.activeProfile?.name.orEmpty()
        else -> settings.profiles.filter { VpnServerSwitchEngine.isSyncedProfile(it) && VpnServerSwitchEngine.inferCountryCode(it) == target }
            .map { it.name }.let { names -> names.take(MAX_NAMES).joinToString(", ") + if (names.size > MAX_NAMES) "…" else "" }
    }
    val automatic = stringResource(R.string.vpn_route_automatic).takeIf { settings.automaticTarget(kind) == target }
    return listOfNotNull(automatic, servers.ifEmpty { null }).joinToString(" · ")
}

private fun VpnSettings.hasBackup(kind: TrafficKind): Boolean {
    val ways = activeProfile?.let { routeWays(kind, it) } ?: return false
    return ways.mayGoDirect || ways.options.any { it.rank > 0 }
}

/** "Japan, South Korea": where [kind] goes when its own country does not answer, or empty without a server for that. */
@Composable
internal fun backupNames(settings: VpnSettings, kind: TrafficKind): String {
    val countries = settings.activeProfile?.let { settings.routeWays(kind, it) }?.options.orEmpty().filter { it.rank > 0 }
        .map { VpnServerSwitchEngine.inferCountryCode(it.server) }.distinct()
    // In a fixed order, because the order of the servers changes with every test
    val ordered = kind.countries.filter { it in countries } + countries.filter { it !in kind.countries }.sorted()
    return ordered.map { countryName(it) }.joinToString(stringResource(R.string.vpn_list_separator))
}

/** What happens when the chosen way does not work. */
@Composable
private fun backupText(settings: VpnSettings, kind: TrafficKind?, mainUse: MainServerUse?): String? {
    if (kind == null) return if (settings.restDirect) mainServerUseReason(mainUse) else null
    val country = settings.routeOf(kind).country ?: return null
    return when {
        settings.onlyChosenCountries -> stringResource(R.string.vpn_route_backup_off)
        !settings.hasBackup(kind) -> null
        kind.needsServer -> stringResource(R.string.vpn_route_backup_ai, backupNames(settings, kind))
        else -> stringResource(R.string.vpn_route_backup, targetName(country), targetName(settings.chosenTarget(null)))
    }
}

private const val MAX_NAMES = 2

@Composable
private fun RouteSites(settings: VpnSettings, kind: TrafficKind, onChange: (VpnSettings) -> Unit) {
    var typed by rememberSaveable(kind) { mutableStateOf("") }
    val site = AdBlockListManager.normalizeCustomDomain(typed)
    val route = settings.routeOf(kind)
    AppCard(contentPadding = PaddingValues(vertical = 16.dp)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.vpn_route_sites), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Text(stringResource(R.string.vpn_route_sites_hint, stringResource(kind.info.titleRes)), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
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
                    hint = targetName(settings.chosenTarget(kind)),
                    removeLabel = stringResource(R.string.adb_remove_site, own),
                    onRemove = { onChange(settings.withRoute(route.copy(sites = route.sites - own))) }
                )
            }
        }
    }
}
