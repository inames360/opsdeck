package com.opsdeck.app.ui.dashboard

import com.opsdeck.app.ui.vpn.vpnTitleRes
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.opsdeck.app.model.SecurityPreferences
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.XrayConfigBuilder
import com.opsdeck.app.vpn.carriesOnly
import com.opsdeck.app.vpn.onlyHintRes

@Composable
fun HomeFastVpnCard(onOpenVpn: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val messenger = LocalAppMessenger.current
    val prefs = remember(context) { com.opsdeck.app.model.AppContainer.get(context).securityPreferences }
    val runtime by OpsDeckVpnService.state.collectAsStateWithLifecycle()
    val vpnSettingsVer by SecurityPreferences.vpnSettingsVersion.collectAsStateWithLifecycle()
    val settingsSnapshot = remember(vpnSettingsVer, runtime.state, runtime.activeProfileId) {
        prefs.loadVpnSettings()
    }
    val savedProfile = settingsSnapshot.activeProfile
    val isCoreAvailable = remember { com.opsdeck.app.vpn.XrayCoreBridge.isCoreBundled() }
    val isReady = remember(settingsSnapshot) {
        if (settingsSnapshot.adBlockOnlyMode) {
            true
        } else {
            val active = settingsSnapshot.activeProfile
            val anySynced = settingsSnapshot.profiles.any { com.opsdeck.app.vpn.VpnServerSwitchEngine.isSyncedProfile(it) }
            val allowAutoPick = settingsSnapshot.switchRule != com.opsdeck.app.vpn.VpnServerSwitchRule.MANUAL_STRICT && anySynced
            active != null && (XrayConfigBuilder.parseProxyUri(active.vlessUri) != null || allowAutoPick)
        }
    }
    var pendingProfileId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var lastToggleAtMonoMs by remember { androidx.compose.runtime.mutableLongStateOf(0L) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val startId = pendingProfileId
            OpsDeckVpnService.startVpn(
                context,
                startId,
                honorSwitchRule = startId != OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            // Without this the button looks broken: Android's dialog closed and nothing happened
            messenger.notify(context, "VPN permission denied. Tap Connect to ask again.", FeedbackLevel.WARNING)
        }
        pendingProfileId = null
    }

    val isConnected = runtime.state == VpnConnectionState.CONNECTED
    val isAdBlockOnlyConnected = isConnected && runtime.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY
    val isConnecting = runtime.state == VpnConnectionState.CONNECTING

    AppCard(
        modifier = modifier,
        onClick = onOpenVpn,
        onClickLabel = "Open VPN tab",
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Shield,
                contentDescription = null,
                tint = when {
                    isConnected && runtime.health == com.opsdeck.app.vpn.VpnHealth.DEGRADED -> AppColors.warning
                    isConnected -> AppColors.success
                    runtime.state == VpnConnectionState.ERROR -> AppColors.danger
                    else -> AppColors.primary
                },
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    // The same words as on the VPN tab
                    text = "VPN · " + stringResource(vpnTitleRes(runtime.state, runtime.health, isAdBlockOnlyConnected, runtime.carriesOnly, runtime.phase)),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (runtime.state == VpnConnectionState.ERROR) AppColors.danger else AppColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val serverName = runtime.activeProfileName.takeIf { isConnected || isConnecting }?.ifBlank { null } ?: savedProfile?.name
                val only = runtime.carriesOnly
                val onlyHint = only?.let { stringResource(onlyHintRes(it)) }.orEmpty()
                Text(
                    text = when {
                        isAdBlockOnlyConnected -> "Ads are blocked, no VPN"
                        isConnected -> buildString {
                            // The main server may carry nothing while everything else goes without VPN
                            if (only != null) append(onlyHint) else append(serverName ?: "VPN")
                            if (only == null && runtime.lastDelayMs > 0L) append(" · ${runtime.lastDelayMs} ms")
                            append(" · ↓ ${OpsDeckVpnService.formatRate(runtime.proxyRxBytesPerSec)}")
                        }
                        isConnecting -> serverName ?: "VPN"
                        runtime.state == VpnConnectionState.ERROR && runtime.statusMessage.isNotBlank() -> runtime.statusMessage
                        !isCoreAvailable -> "VPN engine missing from this build (libv2ray.aar)"
                        settingsSnapshot.adBlockOnlyMode -> "Ready to block ads without a VPN"
                        !isReady -> "Tap Setup to finish the VPN profile"
                        else -> serverName ?: "Add a server to start"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        runtime.state == VpnConnectionState.ERROR -> AppColors.danger
                        !isCoreAvailable -> AppColors.warning
                        else -> AppColors.textSecondary
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = {
                    val nowMono = System.nanoTime() / 1_000_000L
                    if (lastToggleAtMonoMs > 0L && (nowMono - lastToggleAtMonoMs) in 0L..599L) return@Button
                    lastToggleAtMonoMs = nowMono
                    if (!isCoreAvailable && !isConnected && !isConnecting) {
                        onOpenVpn()
                        return@Button
                    }
                    if (isConnected || isConnecting) {
                        OpsDeckVpnService.stopVpn(context)
                    } else {
                        val vpnSettings = prefs.loadVpnSettings()
                        val startRequest = com.opsdeck.app.vpn.TunnelRouter.startRequest(vpnSettings)
                        if (startRequest.isAdBlockOnly) {
                            // Block Ad Only is the saved mode: start it, not the remote profile (TUN always needed).
                            val prep = runCatching { VpnService.prepare(context) }.getOrNull()
                            if (prep != null) {
                                pendingProfileId = startRequest.profileId
                                runCatching { vpnPermissionLauncher.launch(prep) }.onFailure { onOpenVpn() }
                            } else {
                                runCatching { OpsDeckVpnService.startVpn(context, startRequest.profileId, startRequest.honorSwitchRule) }
                                    .onFailure { onOpenVpn() }
                            }
                            return@Button
                        }
                        val target = vpnSettings.activeProfile
                        val hasSynced = vpnSettings.profiles.any { com.opsdeck.app.vpn.VpnServerSwitchEngine.isSyncedProfile(it) }
                        val canAutoPick = vpnSettings.switchRule != com.opsdeck.app.vpn.VpnServerSwitchRule.MANUAL_STRICT && hasSynced
                        val isTargetReady = target != null &&
                            (XrayConfigBuilder.parseProxyUri(target.vlessUri) != null || canAutoPick)
                        if (target == null || !isTargetReady) {
                            onOpenVpn()
                        } else {
                            val prepIntent = if (!startRequest.needsTun) {
                                null
                            } else {
                                runCatching { VpnService.prepare(context) }.getOrNull()
                            }
                            if (prepIntent != null) {
                                pendingProfileId = target.id
                                runCatching { vpnPermissionLauncher.launch(prepIntent) }.onFailure { onOpenVpn() }
                            } else {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                runCatching { OpsDeckVpnService.startVpn(context, target.id) }.onFailure { onOpenVpn() }
                            }
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isConnected || isConnecting) AppColors.surfaceVariant else AppColors.primary,
                    contentColor = if (isConnected || isConnecting) AppColors.textPrimary else AppColors.onStatus
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    text = when {
                        isConnected -> "Disconnect"
                        isConnecting -> "Cancel"
                        !isCoreAvailable || !isReady -> "Setup"
                        else -> "Connect"
                    }
                )
            }
        }
    }
}
