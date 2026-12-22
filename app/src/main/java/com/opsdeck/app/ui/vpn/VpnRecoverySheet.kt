package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.ui.components.AppBottomSheet
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.SheetHeader
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.VpnEventKind
import com.opsdeck.app.vpn.VpnEventTimeline
import com.opsdeck.app.vpn.XrayCoreBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Guided 1-tap VPN Recovery & Live Event Timeline sheet.
 * Consolidates tunnel probe, REALITY SNI tester, profile/CF Clean-IP editor, and recent VPN events
 * in one place whenever a tunnel errors or stalls.
 */
@Composable
fun VpnRecoverySheet(
    activeProfileName: String,
    probeTestUrl: String,
    onReconnect: () -> Unit,
    onOpenSniTester: () -> Unit,
    onEditActiveProfile: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val events by VpnEventTimeline.events.collectAsStateWithLifecycle()
    var isProbing by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<String?>(null) }
    var isSpeedTesting by remember { mutableStateOf(false) }
    var speedResult by remember { mutableStateOf<String?>(null) }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = "VPN Recovery & Timeline",
            subtitle = activeProfileName.ifBlank { "No active server" },
            icon = Icons.Default.Build,
            onClose = onDismiss
        )

        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            item(key = "recovery_actions", contentType = "recovery_card") {
                AppCard {
                    Text("Guided Recovery Steps", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Test the tunnel first, then switch SNI / CF Clean IP or reconnect.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (isProbing) return@Button
                                scope.launch {
                                    isProbing = true
                                    probeResult = null
                                    val coreGen = XrayCoreBridge.currentGeneration()
                                    val probeSessionId = com.opsdeck.app.vpn.OpsDeckVpnService.state.value.sessionId
                                    try {
                                        val ms = withContext(Dispatchers.IO) {
                                            com.opsdeck.app.vpn.VpnServiceRuntimeSupport.probeLiveTunnelDelay(
                                                primaryUrl = probeTestUrl,
                                                coreGeneration = coreGen,
                                                isStillLive = {
                                                    val s = com.opsdeck.app.vpn.OpsDeckVpnService.state.value
                                                    s.state == com.opsdeck.app.vpn.VpnConnectionState.CONNECTED && s.sessionId == probeSessionId
                                                }
                                            )
                                        }
                                        if (com.opsdeck.app.vpn.OpsDeckVpnService.state.value.state == com.opsdeck.app.vpn.VpnConnectionState.CONNECTED) {
                                            com.opsdeck.app.vpn.OpsDeckVpnService.updateMeasuredDelay(ms, context, probeSessionId)
                                        }
                                        probeResult = if (ms > 0L) "Tunnel healthy · $ms ms" else "Tunnel unreachable — try Reconnect, SNI, or CF Clean IP"
                                    } finally {
                                        isProbing = false
                                    }
                                }
                            },
                            enabled = !isProbing,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isProbing) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = AppColors.onStatus)
                            } else {
                                Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("1. Probe", fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onReconnect()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Reconnect", fontSize = 12.sp)
                        }
                    }

                    if (probeResult != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = probeResult.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = if (probeResult?.startsWith("Tunnel healthy") == true) AppColors.success else AppColors.warning
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            if (isSpeedTesting) return@OutlinedButton
                            scope.launch {
                                isSpeedTesting = true
                                speedResult = null
                                val res = com.opsdeck.app.model.HttpTransport.probeDownloadSpeedKbps()
                                speedResult = res.fold(
                                    onSuccess = { r -> "Download speed: ${r.formatSpeed()} (${r.bytesRead / 1024} KB in ${r.elapsedMs} ms)" },
                                    onFailure = { e -> "Speed test failed: ${e.localizedMessage ?: "unreachable"}" }
                                )
                                isSpeedTesting = false
                            }
                        },
                        enabled = !isSpeedTesting,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isSpeedTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("Testing 1 MB download…", fontSize = 12.sp)
                        } else {
                            Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Speed Sanity Test (1 MB)", fontSize = 12.sp)
                        }
                    }
                    if (speedResult != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = speedResult.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = if (speedResult?.startsWith("Download speed") == true) AppColors.success else AppColors.warning
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenSniTester()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("2. REALITY SNI", fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onEditActiveProfile()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("3. CF Clean IP", fontSize = 12.sp)
                        }
                    }
                }
            }

            item(key = "timeline_header", contentType = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent VPN Events (${events.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = AppColors.textPrimary
                    )
                    if (events.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { VpnEventTimeline.clear() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text("Clear", fontSize = 11.sp)
                        }
                    }
                }
            }

            if (events.isEmpty()) {
                item(key = "timeline_empty", contentType = "empty") {
                    AppCard {
                        Text(
                            text = "No VPN lifecycle events recorded in this session yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                    }
                }
            } else {
                items(
                    items = events,
                    key = { if (it.seq > 0L) it.seq else "${it.timestampMs}_${it.kind}_${it.profileName}" },
                    contentType = { "vpn_event_row" }
                ) { ev ->
                    val level = when (ev.kind) {
                        VpnEventKind.CONNECTED -> StatusLevel.OK
                        VpnEventKind.ERROR -> StatusLevel.CRITICAL
                        VpnEventKind.FAILOVER, VpnEventKind.WATCHDOG, VpnEventKind.NETWORK_DROP -> StatusLevel.WARNING
                        VpnEventKind.DISCONNECTED -> StatusLevel.UNKNOWN
                    }
                    AppCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusChip(text = ev.kind.label, level = level)
                            Text(
                                text = timeFmt.format(Date(ev.timestampMs)),
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textMuted
                            )
                        }
                        if (ev.profileName.isNotBlank() || ev.detail.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = listOf(ev.profileName, ev.detail).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = AppColors.textPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}
