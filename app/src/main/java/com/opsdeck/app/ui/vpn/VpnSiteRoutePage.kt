package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ChoiceRow
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.GeositeAdsReader
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.chosenTarget
import com.opsdeck.app.vpn.routedSites
import com.opsdeck.app.vpn.withRoutedSite
import com.opsdeck.app.vpn.withoutRoutedSite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A site that the lists put in the wrong place: the user names it and says which way it goes. */
internal fun LazyListScope.vpnSiteRoutePageItems(settings: VpnSettings, onChange: (VpnSettings) -> Unit) {
    item(key = "vpn_site_which") { WrongSiteCard(settings, onChange) }
    val own = settings.routedSites
    if (own.isNotEmpty()) item(key = "vpn_site_own") {
        SettingsGroup(stringResource(R.string.vpn_site_own)) {
            own.forEach { (site, kind) ->
                key(site) {
                    RemovableRow(
                        title = site,
                        hint = wayOf(settings, kind),
                        removeLabel = stringResource(R.string.adb_remove_site, site),
                        onRemove = { onChange(settings.withoutRoutedSite(site)) }
                    )
                }
            }
        }
    }
}

/** "China → No VPN". */
@Composable
private fun wayOf(settings: VpnSettings, kind: TrafficKind?): String = "${kindTitle(kind)} → ${targetName(settings.chosenTarget(kind))}"

@Composable
private fun WrongSiteCard(settings: VpnSettings, onChange: (VpnSettings) -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    // People mean the whole site, and a rule for a name holds for everything below it
    val site = AdBlockListManager.normalizeCustomDomain(typed)?.removePrefix("www.")?.takeIf { '.' in it }
    val listed = rememberListOf(site)
    val own = settings.routedSites.find { it.first == site }
    AppCard(contentPadding = PaddingValues(top = 16.dp, bottom = 4.dp)) {
        Column {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                Text(stringResource(R.string.vpn_site_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    singleLine = true,
                    placeholder = { Text("example.com") },
                    isError = typed.isNotBlank() && site == null
                )
                if (site != null) nowText(settings, site, own, listed)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary, modifier = Modifier.padding(top = 8.dp))
                }
            }
            if (site != null) Column(Modifier.selectableGroup()) {
                (TrafficKind.entries + null).forEach { kind ->
                    key(kind) {
                        ChoiceRow(
                            title = kindTitle(kind),
                            subtitle = targetName(settings.chosenTarget(kind)),
                            selected = own != null && own.second == kind,
                            onSelect = { if (own == null || own.second != kind) onChange(settings.withRoutedSite(kind, site)) }
                        )
                    }
                }
            }
        }
    }
}

/** Where the site goes now and why; null for the moment until the lists were read. */
@Composable
private fun nowText(settings: VpnSettings, site: String, own: Pair<String, TrafficKind?>?, listed: GeositeAdsReader.SiteList?): String? {
    // A name above it that the user chose counts for it too, the most exact one first
    val above = settings.routedSites.filter { site.endsWith(".${it.first}") }.maxByOrNull { it.first.length }
    return when {
        own != null -> stringResource(R.string.vpn_site_now_own, wayOf(settings, own.second))
        above != null -> stringResource(R.string.vpn_site_now_above, wayOf(settings, above.second), above.first)
        listed == null -> null
        listed is GeositeAdsReader.SiteList.Of -> stringResource(R.string.vpn_site_now_listed, wayOf(settings, listed.kind))
        listed == GeositeAdsReader.SiteList.Other -> stringResource(R.string.vpn_site_now_listed, wayOf(settings, null))
        else -> stringResource(R.string.vpn_site_now_unknown)
    }
}

/** The list that [site] is on, once the user stops typing. */
@Composable
private fun rememberListOf(site: String?): GeositeAdsReader.SiteList? {
    val context = LocalContext.current.applicationContext
    val found by produceState<Pair<String, GeositeAdsReader.SiteList>?>(null, site) {
        if (site == null) return@produceState
        delay(TYPING_MS)
        value = site to withContext(Dispatchers.IO) { GeositeAdsReader.findList(context, site) }
    }
    return found?.takeIf { it.first == site }?.second
}

private const val TYPING_MS = 400L
