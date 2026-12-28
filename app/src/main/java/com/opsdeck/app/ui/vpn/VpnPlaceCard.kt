package com.opsdeck.app.ui.vpn

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.SegmentedChoice
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.PlaceFinder
import com.opsdeck.app.vpn.TrafficKind
import com.opsdeck.app.vpn.VpnPlace
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.activePlace
import com.opsdeck.app.vpn.aiServerAbroad
import com.opsdeck.app.vpn.hasUsualRoutes
import com.opsdeck.app.vpn.placeToOffer
import com.opsdeck.app.vpn.routeOf
import com.opsdeck.app.vpn.sendsAiThroughServer

@get:StringRes
internal val VpnPlace.titleRes: Int
    get() = when (this) {
        VpnPlace.MAINLAND -> R.string.vpn_place_mainland
        VpnPlace.HONG_KONG -> R.string.vpn_place_hong_kong
        VpnPlace.ABROAD -> R.string.vpn_place_abroad
    }

/** Read again whenever the user comes back to the app. */
@Composable
private fun rememberFoundPlace(): PlaceFinder.Found? {
    val context = LocalContext.current
    var found by remember { mutableStateOf<PlaceFinder.Found?>(null) }
    LifecycleResumeEffect(context) {
        found = PlaceFinder.find(context)
        onPauseOrDispose { }
    }
    return found
}

/** One tap sets the routes for the place the user is in. After a trip it offers the new place, but never switches by itself. */
@Composable
internal fun VpnPlaceCard(settings: VpnSettings, onChoose: (VpnPlace) -> Unit, onKeep: (VpnPlace?) -> Unit, onAiThroughServer: (Boolean) -> Unit) {
    PlaceCardContent(settings, rememberFoundPlace(), onChoose, onKeep, onAiThroughServer)
}

@Composable
internal fun PlaceCardContent(
    settings: VpnSettings,
    found: PlaceFinder.Found?,
    onChoose: (VpnPlace) -> Unit,
    /** Stay although the phone is in this place; null = back where the routes fit, so the next trip is offered again. */
    onKeep: (VpnPlace?) -> Unit,
    onAiThroughServer: (Boolean) -> Unit
) {
    val place = settings.activePlace
    val isBack = place != null && found?.place == place && settings.placeKept != null
    LaunchedEffect(isBack) { if (isBack) onKeep(null) }
    AppCard {
        Text(stringResource(R.string.vpn_place_title), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
        SegmentedChoice(
            options = VpnPlace.entries,
            selected = place,
            label = { stringResource(it.titleRes) },
            onSelect = onChoose,
            modifier = Modifier.fillMaxWidth()
        )
        Text(placeHint(settings, place), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        if (place == VpnPlace.ABROAD && settings.aiServerAbroad() != null) {
            SwitchRow(
                title = stringResource(R.string.vpn_place_ai),
                subtitle = stringResource(R.string.vpn_place_ai_hint),
                checked = settings.sendsAiThroughServer,
                onCheckedChange = onAiThroughServer,
                modifier = Modifier.padding(vertical = 8.dp),
                titleStyle = MaterialTheme.typography.titleSmall
            )
        }
        val offer = settings.placeToOffer(found?.place)
        if (found != null && offer != null) PlaceOffer(offer, found.isRoaming, onChoose, onKeep)
    }
}

@Composable
internal fun placeHint(settings: VpnSettings, place: VpnPlace?): String {
    if (place == null) return stringResource(R.string.vpn_place_hint)
    if (!settings.hasUsualRoutes(place)) return stringResource(R.string.vpn_place_own, routesValue(settings, separator = " · "))
    val lacksHongKong = settings.routeOf(TrafficKind.HONG_KONG).target.isEmpty()
    val isAiDirect = !settings.sendsAiThroughServer
    if (lacksHongKong && place == VpnPlace.ABROAD && isAiDirect) return stringResource(R.string.vpn_place_abroad_no_hk)
    val hint = stringResource(
        when (place) {
            VpnPlace.MAINLAND -> R.string.vpn_place_mainland_hint
            VpnPlace.HONG_KONG -> R.string.vpn_place_hong_kong_hint
            VpnPlace.ABROAD -> when {
                isAiDirect -> R.string.vpn_place_abroad_ai_direct_hint
                lacksHongKong -> R.string.vpn_place_hong_kong_hint
                else -> R.string.vpn_place_abroad_hint
            }
        }
    )
    return if (lacksHongKong) "$hint ${stringResource(R.string.vpn_place_no_hk_server)}" else hint
}

@Composable
private fun PlaceOffer(offer: VpnPlace, isRoaming: Boolean, onChoose: (VpnPlace) -> Unit, onKeep: (VpnPlace?) -> Unit) {
    val name = stringResource(offer.titleRes)
    Text(stringResource(R.string.vpn_place_offer, name), style = MaterialTheme.typography.bodyMedium, color = AppColors.warning)
    if (offer == VpnPlace.MAINLAND && isRoaming) {
        Text(stringResource(R.string.vpn_place_offer_roaming), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = { onKeep(offer) }) { Text(stringResource(R.string.vpn_place_stay)) }
        Button(onClick = { onChoose(offer) }) { Text(stringResource(R.string.vpn_place_switch, name)) }
    }
}
