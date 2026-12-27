package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.SegmentedChoice
import com.opsdeck.app.ui.components.softTint
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnPlace
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.activePlace

/** What a new user sees instead of the VPN page until the first connection: server, place, connect. */
@Composable
internal fun VpnSetupCard(
    settings: VpnSettings,
    onAddServer: () -> Unit,
    onChoosePlace: (VpnPlace) -> Unit,
    onConnect: () -> Unit,
    onBlockAdsOnly: () -> Unit,
    onSkip: () -> Unit
) {
    // The one that Connect starts
    val server = settings.activeProfile?.takeIf { it.vlessUri.isNotBlank() } ?: settings.profiles.firstOrNull { it.vlessUri.isNotBlank() }
    val place = settings.activePlace
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            Text(
                text = stringResource(R.string.vpn_setup_title),
                style = MaterialTheme.typography.headlineSmall,
                color = AppColors.textPrimary,
                modifier = Modifier.semantics { heading() }
            )
            Step(1, stringResource(R.string.vpn_setup_server), server?.name ?: stringResource(R.string.vpn_setup_server_hint), isDone = server != null) {
                if (server == null) Button(onClick = onAddServer) { Text(stringResource(R.string.vpn_add_server)) }
                else OutlinedButton(onClick = onAddServer) { Text(stringResource(R.string.vpn_setup_another)) }
            }
            Step(2, stringResource(R.string.vpn_place_title), placeHint(settings, place), isDone = place != null) {
                SegmentedChoice(
                    options = VpnPlace.entries,
                    selected = place,
                    label = { stringResource(it.titleRes) },
                    onSelect = onChoosePlace,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Step(3, stringResource(R.string.vpn_setup_connect), stringResource(R.string.vpn_setup_connect_hint), isDone = false) {
                Button(onClick = onConnect, enabled = server != null) { Text(stringResource(R.string.vpn_connect)) }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBlockAdsOnly, modifier = Modifier.weight(1f, fill = false)) { Text(stringResource(R.string.vpn_setup_ads_only)) }
                TextButton(onClick = onSkip) { Text(stringResource(R.string.vpn_setup_skip)) }
            }
        }
    }
}

@Composable
private fun Step(number: Int, title: String, hint: String, isDone: Boolean, action: @Composable () -> Unit) {
    val tint = if (isDone) AppColors.success else AppColors.primary
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(modifier = Modifier.size(28.dp).clip(CircleShape).background(tint.softTint()), contentAlignment = Alignment.Center) {
            if (isDone) Icon(Icons.Default.Check, contentDescription = stringResource(R.string.vpn_setup_done), tint = tint, modifier = Modifier.size(18.dp))
            else Text("$number", style = MaterialTheme.typography.labelLarge, color = tint)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            action()
        }
    }
}

/** Whether the first steps are over on this phone. */
@Stable
internal class VpnSetupState(private val prefs: SecurityPreferences) {
    /** The usual page shows how a connection starts and why one failed. */
    fun isShown(state: VpnConnectionState): Boolean = !isDone && state == VpnConnectionState.DISCONNECTED

    var isDone by mutableStateOf(prefs.isVpnSetupDone)
        private set

    fun finish() {
        if (isDone) return
        prefs.isVpnSetupDone = true
        isDone = true
    }
}

/** A connection ends the first steps, however it was started, also from the tile or the AdBlock page. */
@Composable
internal fun rememberVpnSetup(state: VpnConnectionState): VpnSetupState {
    val context = LocalContext.current
    val setup = remember(context) { VpnSetupState(AppContainer.get(context).securityPreferences) }
    LaunchedEffect(state) { if (state == VpnConnectionState.CONNECTED) setup.finish() }
    return setup
}
