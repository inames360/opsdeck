package com.opsdeck.app.ui.vpn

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
import com.opsdeck.app.ui.components.softTint
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.AdBlockDomainInspector
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnHealthPolicy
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
        isConnected -> if (isAdBlockOnly) "Stop ad blocking" else "Disconnect VPN"
        else -> if (isAdBlockOnly) "Start ad blocking without VPN" else "Connect VPN"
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
                            isConnecting -> "Cancel connecting"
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
                                .semantics { contentDescription = "Connecting, tap to cancel" },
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
                    text = VpnHealthPolicy.heroTitle(runtime.state, runtime.health, isAdBlockOnly),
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
                        isAdBlockOnly -> "Block Ad Only · direct internet"
                        isConnected -> runtime.activeProfileName
                        settings.activeProfile != null -> settings.activeProfile?.name.orEmpty()
                        else -> "No VPN profiles configured — import a config or add a server"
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
                    listOf(false to "VPN", true to "Ads only, no VPN").forEachIndexed { index, (adOnly, label) ->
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
                    StatusChip(
                        text = settings.switchRule.shortLabel,
                        level = StatusLevel.OK
                    )
                }
                val baseRoutingLabel = when (displayedRouting) {
                    VpnRoutingMode.GLOBAL_NO_ROUTING -> "No Routing"
                    VpnRoutingMode.BYPASS_LAN_AND_PRIVATE -> "Split LAN"
                    VpnRoutingMode.BYPASS_LAN_AND_CN -> "LAN + CN"
                    VpnRoutingMode.BYPASS_LAN_CN_HK -> "LAN + CN + HK"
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
                    StatusChip(
                        text = routingChipLabel,
                        level = StatusLevel.OK
                    )
                }
                val cfBadge = remember(displayedProfile?.cdnAddressOverride, displayedProfile?.cdnPortOverride, displayedProfile?.vlessUri) {
                    val uriPort = displayedProfile?.vlessUri
                        ?.let { com.opsdeck.app.vpn.XrayConfigBuilder.parseProxyUri(it)?.port }
                        ?: 443
                    displayedProfile?.cfOverrideBadgeLabel(defaultPort = uriPort)
                }
                if (cfBadge != null && !isAdBlockOnly) {
                    StatusChip(text = cfBadge, level = StatusLevel.OK)
                }
                if (displayedAdBlock) {
                    val adBlockChipLabel = if (isConnected && runtime.adBlockDomainCount > 0) {
                        "AdBlock · ${AdBlockDomainInspector.formatCompactRuleCount(runtime.adBlockDomainCount)}"
                    } else {
                        "AdBlock"
                    }
                    StatusChip(text = adBlockChipLabel, level = StatusLevel.OK)
                }
                if (isConnected && runtime.lanHttpPort > 0) {
                    StatusChip(text = "LAN :${runtime.lanHttpPort}", level = StatusLevel.OK)
                }
                StatusChip(
                    text = if (isConnected && runtime.perAppSummary.isNotBlank()) {
                        runtime.perAppSummary
                    } else if (!settings.adBlockOnlyMode && settings.tunnelMode == com.opsdeck.app.vpn.VpnTunnelMode.PROXY_ONLY) {
                        "Local Proxy"
                    } else when (settings.perAppMode) {
                        PerAppProxyMode.ALL_APPS -> "All Apps"
                        PerAppProxyMode.BYPASS_SELECTED -> "Bypass ${settings.selectedAppPackages.size}"
                        PerAppProxyMode.ONLY_SELECTED -> "Only ${settings.selectedAppPackages.size}"
                    },
                    level = StatusLevel.UNKNOWN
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
                                        "Real proxy delay: $delayMs ms"
                                    } else {
                                        "No traffic through this server. Try Sync (SSH) in VPN Config or pick another server."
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
                                isDegraded -> "Failed"
                                runtime.lastDelayMs > 0 -> "${runtime.lastDelayMs} ms"
                                else -> "Ping"
                            },
                            fontSize = 11.sp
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
                        text = if (runtime.state == VpnConnectionState.ERROR || isDegraded) "Recover" else "Events",
                        fontSize = 11.sp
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
                            Text("Proxy (Xray)", style = MaterialTheme.typography.labelSmall, color = AppColors.primary)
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
                            Text("Direct (Bypass)", style = MaterialTheme.typography.labelSmall, color = AppColors.success)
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
