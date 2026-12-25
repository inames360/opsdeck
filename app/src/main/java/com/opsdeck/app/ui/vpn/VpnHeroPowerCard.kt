package com.opsdeck.app.ui.vpn

import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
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
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.TagChip
import com.opsdeck.app.ui.components.softTint
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.AdBlockDomainInspector
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayCoreBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Isolated leaf composable collecting live 2-3s Proxy vs Direct speed updates so the rest
 * of the VPN tab (server list, AdBlock lists, Per-App rows) experiences zero recomposition.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VpnHeroPowerCard(
    settings: VpnSettings,
    onToggleConnect: (currentlyActive: Boolean) -> Unit,
    onOpenRecovery: () -> Unit = {},
    onSelectAdBlockOnly: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current
    val runtime by OpsDeckVpnService.state.collectAsStateWithLifecycle()
    var isMeasuringDelay by remember { mutableStateOf(false) }
    val isCoreAvailable = remember { XrayCoreBridge.isCoreAvailable() }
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
        VpnConnectionState.CONNECTED -> if (isDegraded) AppColors.warning else AppColors.success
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
                VpnConnectionState.CONNECTED -> AppColors.success.copy(alpha = 0.55f)
                VpnConnectionState.ERROR -> AppColors.danger.copy(alpha = 0.75f)
                else -> AppColors.outline
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(104.dp)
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
                            messenger.notify(context, XrayCoreBridge.MISSING_CORE_HINT, FeedbackLevel.WARNING)
                        } else {
                            onToggleConnect(isConnected || isConnecting)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(76.dp)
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
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(vpnTitleRes(runtime.state, runtime.health, isAdBlockOnly)),
                    style = MaterialTheme.typography.titleLarge,
                    color = when (runtime.state) {
                        VpnConnectionState.CONNECTED -> when {
                            isDegraded -> AppColors.warning
                            isVerifying -> AppColors.primary
                            else -> AppColors.success
                        }
                        VpnConnectionState.ERROR -> AppColors.danger
                        VpnConnectionState.CONNECTING -> AppColors.warning
                        VpnConnectionState.DISCONNECTED -> AppColors.textPrimary
                    }
                )
                Text(
                    text = when {
                        isAdBlockOnly -> stringResource(R.string.vpn_adonly_subtitle)
                        isConnected -> runtime.activeProfileName
                        settings.activeProfile != null -> settings.activeProfile?.name.orEmpty()
                        else -> stringResource(R.string.vpn_no_profiles)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (runtime.state == VpnConnectionState.ERROR) {
                    Text(
                        text = runtime.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.danger
                    )
                } else if (!isCoreAvailable) {
                    Text(
                        text = XrayCoreBridge.MISSING_CORE_HINT,
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.warning
                    )
                }
            }

            if (!isConnected && !isConnecting) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    listOf(false to "VPN", true to stringResource(R.string.vpn_mode_adonly)).forEachIndexed { index, (adOnly, label) ->
                        SegmentedButton(
                            selected = isAdBlockOnly == adOnly,
                            onClick = { if (isAdBlockOnly != adOnly) onSelectAdBlockOnly(adOnly) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = 2)
                        ) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            val displayedProfile = (if (isConnected) settings.profiles.find { it.id == runtime.activeProfileId } else null)
                ?: settings.activeProfile
            val displayedRouting = if (isConnected) runtime.routingMode else settings.effectiveRoutingMode(displayedProfile)
            val displayedAdBlock = isAdBlockOnly || if (isConnected) runtime.adBlockEnabled else settings.effectiveAdBlock(displayedProfile)

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Switch rule, routing and CDN only apply to a proxy server
                if (!isAdBlockOnly) {
                    TagChip(text = stringResource(settings.switchRule.shortRes))
                }
                val baseRoutingLabel = when (displayedRouting) {
                    VpnRoutingMode.GLOBAL_NO_ROUTING -> stringResource(R.string.vpn_routing_none)
                    VpnRoutingMode.BYPASS_LAN_AND_PRIVATE -> stringResource(R.string.vpn_routing_split_lan)
                    VpnRoutingMode.BYPASS_LAN_AND_CN -> stringResource(R.string.vpn_routing_lan_cn)
                    VpnRoutingMode.BYPASS_LAN_CN_HK -> stringResource(R.string.vpn_routing_lan_cn_hk)
                }
                val extraGeo = if (displayedRouting.bypassesLan) {
                    val builtIn = displayedRouting.builtInGeoIpCountries.toSet()
                    com.opsdeck.app.vpn.XrayConfigBuilder.normalizeGeoIpBypassCountries(settings.bypassGeoIpCountries)
                        .filter { it !in builtIn }
                } else {
                    emptyList()
                }
                val routingChipLabel = when {
                    extraGeo.isEmpty() -> baseRoutingLabel
                    extraGeo.size == 1 -> "$baseRoutingLabel + ${extraGeo.first()}"
                    else -> "$baseRoutingLabel + ${extraGeo.size} GeoIP"
                }
                if (!isAdBlockOnly) {
                    TagChip(text = routingChipLabel)
                }
                val cfBadge = remember(displayedProfile?.cdnAddressOverride, displayedProfile?.cdnPortOverride, displayedProfile?.vlessUri) {
                    val uriPort = displayedProfile?.vlessUri
                        ?.let { com.opsdeck.app.vpn.XrayConfigBuilder.parseProxyUri(it)?.port }
                        ?: 443
                    displayedProfile?.cfOverrideBadgeLabel(defaultPort = uriPort)
                }
                if (cfBadge != null && !isAdBlockOnly) {
                    TagChip(text = cfBadge)
                }
                if (displayedAdBlock) {
                    val adBlockChipLabel = if (isConnected && runtime.adBlockDomainCount > 0) {
                        "AdBlock · ${AdBlockDomainInspector.formatCompactRuleCount(runtime.adBlockDomainCount)}"
                    } else {
                        "AdBlock"
                    }
                    TagChip(text = adBlockChipLabel)
                }
                if (isConnected && runtime.lanHttpPort > 0) {
                    StatusChip(text = stringResource(R.string.vpn_lan_open_chip, runtime.lanHttpPort), level = StatusLevel.WARNING)
                }
                TagChip(
                    text = if (isConnected && runtime.perAppSummary.isNotBlank()) {
                        runtime.perAppSummary
                    } else if (!settings.adBlockOnlyMode && settings.tunnelMode == com.opsdeck.app.vpn.VpnTunnelMode.PROXY_ONLY) {
                        stringResource(R.string.vpn_local_proxy)
                    } else when (settings.perAppMode) {
                        PerAppProxyMode.ALL_APPS -> stringResource(R.string.vpn_apps_all)
                        PerAppProxyMode.BYPASS_SELECTED -> stringResource(R.string.vpn_apps_bypass, settings.selectedAppPackages.size)
                        PerAppProxyMode.ONLY_SELECTED -> stringResource(R.string.vpn_apps_only, settings.selectedAppPackages.size)
                    }
                )
                if (isConnected && runtime.activeProfileId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) {
                    OutlinedButton(
                        onClick = {
                            if (isMeasuringDelay) return@OutlinedButton
                            scope.launch {
                                isMeasuringDelay = true
                                try {
                                    val probeUrl = settings.probeTestUrl.ifBlank { com.opsdeck.app.vpn.VpnServerSwitchEngine.DEFAULT_PROBE_URL }
                                    val pingSessionId = runtime.sessionId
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
                                    val pingedProfileId = runtime.activeProfileId
                                    if (!pingedProfileId.isNullOrBlank()) {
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
                                    val msg = if (delayMs > 0) {
                                        resources.getString(R.string.vpn_delay_result, delayMs)
                                    } else {
                                        resources.getString(R.string.vpn_no_traffic_hint)
                                    }
                                    messenger.notify(context, msg, if (delayMs > 0) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
                                } finally {
                                    isMeasuringDelay = false
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = when {
                                isMeasuringDelay -> "…"
                                isDegraded -> stringResource(R.string.vpn_ping_failed)
                                runtime.lastDelayMs > 0 -> "${runtime.lastDelayMs} ms"
                                else -> stringResource(R.string.vpn_ping)
                            },
                            fontSize = 12.sp
                        )
                    }
                }
                OutlinedButton(
                    onClick = onOpenRecovery,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (runtime.state == VpnConnectionState.ERROR || isDegraded) stringResource(R.string.vpn_recover) else stringResource(R.string.vpn_events),
                        fontSize = 12.sp
                    )
                }
            }

            if (isConnected) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        color = AppColors.surfaceVariant
                    ) {
                        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.vpn_traffic_proxy), style = MaterialTheme.typography.labelSmall, color = AppColors.primary)
                            Text(
                                text = "↓${OpsDeckVpnService.formatRate(runtime.proxyRxBytesPerSec)}",
                                style = AppTextStyles.metricMedium,
                                color = AppColors.textPrimary
                            )
                            Text(
                                text = "↑${OpsDeckVpnService.formatRate(runtime.proxyTxBytesPerSec)} · ${OpsDeckVpnService.formatBytes(runtime.proxyTotalRxBytes + runtime.proxyTotalTxBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppColors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        color = AppColors.surfaceVariant
                    ) {
                        Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.vpn_traffic_direct), style = MaterialTheme.typography.labelSmall, color = AppColors.success)
                            Text(
                                text = "↓${OpsDeckVpnService.formatRate(runtime.directRxBytesPerSec)}",
                                style = AppTextStyles.metricMedium,
                                color = AppColors.textPrimary
                            )
                            Text(
                                text = "↑${OpsDeckVpnService.formatRate(runtime.directTxBytesPerSec)} · ${OpsDeckVpnService.formatBytes(runtime.directTotalRxBytes + runtime.directTotalTxBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = AppColors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
