package com.opsdeck.app.ui.vpn

import com.opsdeck.app.ui.components.CappedFontScale
import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.softTint
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayCoreBridge
import com.opsdeck.app.vpn.carriesOnly
import com.opsdeck.app.vpn.noTrafficHintRes
import com.opsdeck.app.vpn.onlyHintRes
import com.opsdeck.app.vpn.onlyTitleRes
import com.opsdeck.app.vpn.sendsRestDirect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Isolated leaf composable collecting live 2-3s Proxy vs Direct speed updates so the rest
 * of the VPN tab (server list, AdBlock lists, Per-App rows) experiences zero recomposition.
 */
@Composable
fun VpnHeroPowerCard(
    settings: VpnSettings,
    onToggleConnect: (currentlyActive: Boolean) -> Unit,
    onOpenRecovery: () -> Unit = {},
    onOpenServers: () -> Unit = {},
    onSelectAdBlockOnly: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current
    val runtime by OpsDeckVpnService.state.collectAsStateWithLifecycle()
    var isMeasuringDelay by remember { mutableStateOf(false) }
    val isCoreAvailable = remember { XrayCoreBridge.isCoreBundled() }
    val isConnected = runtime.state == VpnConnectionState.CONNECTED
    // Service-verified end-to-end traffic health: "Protected" is only shown once traffic actually flows
    val isDegraded = isConnected && runtime.health == VpnHealth.DEGRADED
    val isVerifying = isConnected && runtime.health == VpnHealth.VERIFYING
    val isConnecting = runtime.state == VpnConnectionState.CONNECTING
    // A running session shows its own mode; otherwise show the mode the power button would start
    val isAdBlockOnly = if (isConnected || isConnecting) {
        runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
    } else {
        settings.adBlockOnlyMode
    }
    val powerLabel = when {
        isConnected -> if (isAdBlockOnly) stringResource(R.string.vpn_stop_adblock) else stringResource(R.string.vpn_disconnect)
        else -> if (isAdBlockOnly) stringResource(R.string.vpn_start_adblock) else stringResource(R.string.vpn_connect)
    }
    val accentColor = when (runtime.state) {
        VpnConnectionState.CONNECTED -> when {
            isDegraded -> AppColors.warning
            isVerifying -> AppColors.primary
            else -> AppColors.success
        }
        VpnConnectionState.CONNECTING -> AppColors.warning
        VpnConnectionState.ERROR -> AppColors.danger
        VpnConnectionState.DISCONNECTED -> AppColors.primary
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = AppColors.surface,
        border = BorderStroke(
            width = if (isConnected || runtime.state == VpnConnectionState.ERROR) 1.5.dp else 1.dp,
            color = when (runtime.state) {
                VpnConnectionState.CONNECTED -> accentColor.copy(alpha = 0.55f)
                VpnConnectionState.ERROR -> AppColors.danger.copy(alpha = 0.75f)
                else -> AppColors.outline
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(
                        text = stringResource(vpnTitleRes(runtime.state, runtime.health, isAdBlockOnly, runtime.carriesOnly, runtime.phase)),
                        style = MaterialTheme.typography.headlineSmall,
                        color = if (runtime.state == VpnConnectionState.DISCONNECTED) AppColors.textPrimary else accentColor
                    )
                    Text(
                        text = heroSubtitle(runtime, settings, isAdBlockOnly),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textSecondary
                    )
                    if (runtime.state != VpnConnectionState.ERROR && !isCoreAvailable) {
                        Text(stringResource(R.string.vpn_err_no_engine), style = MaterialTheme.typography.bodySmall, color = AppColors.warning)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .clip(CircleShape)
                        .background(accentColor.softTint())
                        // While connecting the icon is a spinner, so the button itself says what a tap does
                        .clickable(
                            role = Role.Button,
                            onClickLabel = when {
                                isConnecting -> stringResource(R.string.vpn_cancel_connecting)
                                else -> powerLabel
                            }
                        ) {
                            if (!isConnected && !isConnecting && !isCoreAvailable) {
                                messenger.notify(context, resources.getString(R.string.vpn_err_no_engine), FeedbackLevel.WARNING)
                            } else {
                                onToggleConnect(isConnected || isConnecting)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(accentColor),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isConnecting) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(28.dp)
                                    .semantics { contentDescription = resources.getString(R.string.vpn_connecting_cancel_hint) },
                                strokeWidth = 3.dp,
                                color = AppColors.onStatus
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.PowerSettingsNew,
                                contentDescription = powerLabel,
                                tint = AppColors.onStatus,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                }
            }
            // Full width: an error can be long
            if (runtime.state == VpnConnectionState.ERROR) {
                Text(runtime.statusMessage, style = MaterialTheme.typography.bodyMedium, color = AppColors.danger)
            } else if (isDegraded) {
                Text(stringResource(runtime.noTrafficHintRes()), style = MaterialTheme.typography.bodyMedium, color = AppColors.textSecondary)
            }

            if (!isConnected && !isConnecting) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    listOf(false to "VPN", true to stringResource(R.string.vpn_mode_adonly)).forEachIndexed { index, (adOnly, label) ->
                        SegmentedButton(
                            selected = isAdBlockOnly == adOnly,
                            onClick = { if (isAdBlockOnly != adOnly) onSelectAdBlockOnly(adOnly) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = 2)
                        ) {
                            CappedFontScale { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }

            if (isConnected) VpnTrafficNumbers(runtime, isAdBlockOnly)
            if (isConnected && runtime.lanHttpPort > 0) {
                StatusChip(text = stringResource(R.string.vpn_lan_open_chip, runtime.lanHttpPort), level = StatusLevel.WARNING)
            }

            if (runtime.state == VpnConnectionState.ERROR || isDegraded) {
                HeroWaysOut(
                    // Another server cannot help while the phone's own connection is the problem
                    hasOtherServer = !isAdBlockOnly && !(isDegraded && runtime.isMainServerIdle) && settings.profiles.size > 1,
                    onOpenRecovery = onOpenRecovery,
                    onOpenServers = onOpenServers
                )
            } else Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onOpenRecovery, contentPadding = PaddingValues(horizontal = Spacing.xs)) {
                    Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.vpn_events))
                }
                if (isConnected && !isAdBlockOnly) {
                    TextButton(
                        enabled = !isMeasuringDelay,
                        contentPadding = PaddingValues(horizontal = Spacing.xs),
                        onClick = {
                            scope.launch {
                                isMeasuringDelay = true
                                try {
                                    if (runtime.isMainServerIdle) {
                                        val (text, works) = testServersInUse(context.applicationContext, settings, runtime)
                                        messenger.notify(context, text, if (works) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
                                        return@launch
                                    }
                                    val delayMs = measureLiveDelay(context, settings, runtime)
                                    val msg = if (delayMs > 0) {
                                        resources.getString(R.string.vpn_delay_result, delayMs)
                                    } else {
                                        resources.getString(runtime.noTrafficHintRes())
                                    }
                                    messenger.notify(context, msg, if (delayMs > 0) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
                                } finally {
                                    isMeasuringDelay = false
                                }
                            }
                        }
                    ) {
                        if (isMeasuringDelay) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vpn_ping))
                    }
                }
            }
        }
    }
}

/** What helps while nothing gets through. The repair sheet holds the connection test too. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroWaysOut(hasOtherServer: Boolean, onOpenRecovery: () -> Unit, onOpenServers: () -> Unit) {
    FlowRow(modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Button(onClick = onOpenRecovery) {
            Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.vpn_recover))
        }
        if (hasOtherServer) OutlinedButton(onClick = onOpenServers) { Text(stringResource(R.string.vpn_other_server)) }
    }
}

/** "Tokyo WS · 48 ms" while connected, otherwise what the power button will do. Names no server where the main one is not in use. */
@Composable
private fun heroSubtitle(runtime: VpnRuntimeSnapshot, settings: VpnSettings, isAdBlockOnly: Boolean): String {
    val serverName = settings.activeProfile?.name
    val only = runtime.carriesOnly
    return when {
        isAdBlockOnly && runtime.state == VpnConnectionState.CONNECTED -> stringResource(R.string.vpn_adonly_subtitle)
        isAdBlockOnly && runtime.state == VpnConnectionState.DISCONNECTED -> stringResource(R.string.vpn_tap_to_block)
        isAdBlockOnly -> stringResource(R.string.vpn_adonly_subtitle)
        // While it checks or has no internet, the title does not say what uses the VPN
        runtime.state == VpnConnectionState.CONNECTED && only != null -> stringResource(
            if (runtime.health == VpnHealth.DEGRADED || runtime.health == VpnHealth.VERIFYING) onlyTitleRes(only) else onlyHintRes(only)
        )
        runtime.state == VpnConnectionState.CONNECTED ->
            if (runtime.lastDelayMs > 0) "${runtime.activeProfileName} · ${runtime.lastDelayMs} ms" else runtime.activeProfileName
        runtime.state == VpnConnectionState.CONNECTING -> runtime.activeProfileName.ifBlank { serverName.orEmpty() }
        serverName == null -> stringResource(R.string.vpn_no_profiles)
        runtime.state == VpnConnectionState.ERROR -> runtime.activeProfileName.ifBlank { serverName }
        settings.sendsRestDirect -> stringResource(R.string.vpn_tap_to_connect_only)
        else -> automaticChoice(settings)?.let { stringResource(R.string.vpn_tap_to_connect_auto, it) }
            ?: stringResource(R.string.vpn_tap_to_connect, serverName)
    }
}

/** Speed and total of this session through the VPN, then each route, or one line for what skips the VPN. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VpnTrafficNumbers(runtime: VpnRuntimeSnapshot, isAdBlockOnly: Boolean) {
    val directTotal = runtime.directTotalRxBytes + runtime.directTotalTxBytes
    val rx = if (isAdBlockOnly) runtime.directRxBytesPerSec else runtime.proxyRxBytesPerSec
    val tx = if (isAdBlockOnly) runtime.directTxBytesPerSec else runtime.proxyTxBytesPerSec
    val total = if (isAdBlockOnly) directTotal else runtime.proxyTotalRxBytes + runtime.proxyTotalTxBytes
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text("↓ ${OpsDeckVpnService.formatRate(rx)}", style = AppTextStyles.metricMedium, color = AppColors.textPrimary)
            Text("↑ ${OpsDeckVpnService.formatRate(tx)}", style = AppTextStyles.metricMedium, color = AppColors.textPrimary)
            Text(
                sessionTotal(OpsDeckVpnService.formatBytes(total), System.currentTimeMillis() - runtime.connectedSinceMs, isTimed = runtime.connectedSinceMs > 0L),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
        }
        if (!isAdBlockOnly && runtime.routeTraffic.isNotEmpty()) {
            VpnRouteSpeeds(runtime, Modifier.padding(top = Spacing.sm))
        } else if (!isAdBlockOnly && directTotal > 0L) {
            Text(
                text = stringResource(
                    R.string.vpn_direct_line,
                    OpsDeckVpnService.formatRate(runtime.directRxBytesPerSec),
                    OpsDeckVpnService.formatRate(runtime.directTxBytesPerSec),
                    OpsDeckVpnService.formatBytes(directTotal)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )
        }
    }
}

/** "297 MB in 3 h 12 min": a short time after a night shows that the VPN had to start again. */
@Composable
internal fun sessionTotal(amount: String, runningMs: Long, isTimed: Boolean): String {
    val minutes = runningMs / 60_000L
    if (!isTimed || minutes < 1L) return stringResource(R.string.vpn_total, amount)
    val time = when {
        minutes < 60L -> stringResource(R.string.vpn_time_min, minutes)
        minutes < 24L * 60L -> stringResource(R.string.vpn_time_h_min, minutes / 60L, minutes % 60L)
        else -> stringResource(R.string.vpn_time_d_h, minutes / (24L * 60L), minutes / 60L % 24L)
    }
    return stringResource(R.string.vpn_total_in, amount, time)
}

/** Real delay of the running tunnel, saved for the server that was measured; 0 or less when nothing came back. */
private suspend fun measureLiveDelay(context: Context, settings: VpnSettings, session: VpnRuntimeSnapshot): Long {
    val probeUrl = settings.probeTestUrl.ifBlank { com.opsdeck.app.vpn.VpnServerSwitchEngine.DEFAULT_PROBE_URL }
    val pingSessionId = session.sessionId
    val coreGen = XrayCoreBridge.currentGeneration()
    val delayMs = withContext(Dispatchers.IO) {
        com.opsdeck.app.vpn.VpnServiceRuntimeSupport.probeLiveTunnelDelay(
            primaryUrl = probeUrl,
            coreGeneration = coreGen,
            isStillLive = {
                val s = OpsDeckVpnService.state.value
                s.state == VpnConnectionState.CONNECTED && s.sessionId == pingSessionId
            }
        )
    }
    // Updates snapshot.health; a failure also triggers an immediate failover check
    OpsDeckVpnService.updateMeasuredDelay(delayMs, context, pingSessionId)
    val pingedProfileId = session.activeProfileId
    // A disconnect or another server in the middle of the test also ends it without an answer
    val isStillRunning = OpsDeckVpnService.state.value.let { it.state == VpnConnectionState.CONNECTED && it.sessionId == pingSessionId }
    // Without internet no server answers, which says nothing about this one
    if (!pingedProfileId.isNullOrBlank() && (delayMs > 0L || (isStillRunning && hasInternet(context)))) {
        withContext(Dispatchers.IO) {
            runCatching {
                val recorded = if (delayMs > 0L) delayMs else com.opsdeck.app.vpn.VpnServerSwitchEngine.DELAY_UNREACHABLE
                val now = System.currentTimeMillis()
                com.opsdeck.app.vpn.VpnLatencyHistoryStore.recordBatch(context, mapOf(pingedProfileId to recorded), now)
                com.opsdeck.app.model.AppContainer.get(context).securityPreferences.updateVpnSettings { cur ->
                    cur.copy(profiles = cur.profiles.map { p ->
                        if (p.id == pingedProfileId) p.copy(lastRealDelayMs = recorded, lastDelayCheckedAtMs = now) else p
                    })
                }
            }
        }
    }
    return delayMs
}
