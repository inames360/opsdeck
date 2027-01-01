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
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppBottomSheet
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ShareUtils
import com.opsdeck.app.ui.components.SheetHeader
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.ConnectionRecorder
import com.opsdeck.app.vpn.VpnEventKind
import com.opsdeck.app.vpn.VpnEventTimeline
import com.opsdeck.app.vpn.BackgroundLimits
import com.opsdeck.app.vpn.VpnReport
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.XrayCoreBridge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    onDismiss: () -> Unit,
    settings: VpnSettings = VpnSettings()
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val events by VpnEventTimeline.events.collectAsStateWithLifecycle()
    var isProbing by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var isSpeedTesting by remember { mutableStateOf(false) }
    var isSharing by remember { mutableStateOf(false) }
    var shareFailed by remember { mutableStateOf(false) }
    var speedResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.US) }

    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = stringResource(R.string.vpn_fix_title),
            subtitle = activeProfileName.ifBlank { stringResource(R.string.vpn_fix_no_server) },
            icon = Icons.Default.Build,
            onClose = onDismiss
        )

        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            item(key = "recovery_actions", contentType = "recovery_card") {
                AppCard {
                    Text(stringResource(R.string.vpn_fix_steps), style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.vpn_fix_steps_hint),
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
                                        probeResult = if (ms > 0L) {
                                            true to resources.getString(R.string.vpn_fix_ok, ms)
                                        } else {
                                            false to resources.getString(R.string.vpn_fix_failed)
                                        }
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
                            Text(stringResource(R.string.vpn_ping), fontSize = 12.sp)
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
                            Text(stringResource(R.string.vpn_fix_reconnect), fontSize = 12.sp)
                        }
                    }

                    probeResult?.let { (isGood, text) ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = if (isGood) AppColors.success else AppColors.warning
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
                                    onSuccess = { r -> true to resources.getString(R.string.vpn_fix_speed_ok, r.formatSpeed(), r.bytesRead / 1024, r.elapsedMs) },
                                    onFailure = { e ->
                                        false to resources.getString(
                                            R.string.vpn_fix_speed_failed,
                                            e.localizedMessage ?: resources.getString(R.string.vpn_fix_unreachable)
                                        )
                                    }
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
                            Text(stringResource(R.string.vpn_fix_speed_running), fontSize = 12.sp)
                        } else {
                            Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.vpn_fix_speed), fontSize = 12.sp)
                        }
                    }
                    speedResult?.let { (isGood, text) ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = if (isGood) AppColors.success else AppColors.warning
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
                            Text(stringResource(R.string.vpn_fix_sni), fontSize = 12.sp)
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
                            Text(stringResource(R.string.vpn_fix_address), fontSize = 12.sp)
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
                        text = stringResource(R.string.vpn_fix_events, events.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = AppColors.textPrimary
                    )
                    if (events.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { VpnEventTimeline.clear() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text(stringResource(R.string.vpn_clear), fontSize = 12.sp)
                        }
                    }
                }
            }

            item(key = "report", contentType = "report") {
                AppCard {
                    Text(stringResource(R.string.vpn_report_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isSharing = true
                                shareFailed = false
                                try {
                                    val now = System.currentTimeMillis()
                                    val text = withContext(Dispatchers.IO) { VpnReport.build(context, settings, BackgroundLimits.read(context), now) }
                                    shareFailed = !ShareUtils.shareTextFile(context, VpnReport.fileName(now), text)
                                } finally {
                                    isSharing = false
                                }
                            }
                        },
                        enabled = !isSharing,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vpn_report_share), fontSize = 12.sp)
                    }
                    if (shareFailed) {
                        Text(stringResource(R.string.vpn_report_failed), style = MaterialTheme.typography.bodySmall, color = AppColors.warning)
                    }
                }
            }

            item(key = "record", contentType = "report") { ConnectionRecordCard() }

            if (events.isEmpty()) {
                item(key = "timeline_empty", contentType = "empty") {
                    AppCard {
                        Text(
                            text = stringResource(R.string.vpn_fix_events_none),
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
                        VpnEventKind.CONNECTED, VpnEventKind.CHECK -> StatusLevel.OK
                        VpnEventKind.ERROR, VpnEventKind.APP_ENDED -> StatusLevel.CRITICAL
                        VpnEventKind.FAILOVER, VpnEventKind.WATCHDOG, VpnEventKind.NETWORK_DROP -> StatusLevel.WARNING
                        VpnEventKind.DISCONNECTED -> StatusLevel.UNKNOWN
                    }
                    AppCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusChip(text = stringResource(ev.kind.labelRes()), level = level)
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

private fun VpnEventKind.labelRes(): Int = when (this) {
    VpnEventKind.CONNECTED -> R.string.vpn_event_connected
    VpnEventKind.DISCONNECTED -> R.string.vpn_event_disconnected
    VpnEventKind.FAILOVER -> R.string.vpn_event_switched
    VpnEventKind.WATCHDOG -> R.string.vpn_event_watchdog
    VpnEventKind.NETWORK_DROP -> R.string.vpn_event_network
    VpnEventKind.ERROR -> R.string.vpn_event_error
    VpnEventKind.CHECK -> R.string.vpn_event_check
    VpnEventKind.APP_ENDED -> R.string.vpn_event_app_ended
}

/** Where the connections of Chinese apps go, for the report: an app that loads nothing does not say why. */
@Composable
private fun ConnectionRecordCard() {
    val context = LocalContext.current
    val recording by ConnectionRecorder.state.collectAsStateWithLifecycle()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isVpnOff by remember { mutableStateOf(false) }
    val isRunning = recording.isRunning(nowMs)
    LaunchedEffect(recording.startedAtMs, recording.endsAtMs) {
        nowMs = System.currentTimeMillis()
        // The button goes back by itself when the time is over
        delay((recording.endsAtMs - nowMs).coerceAtLeast(0L))
        nowMs = System.currentTimeMillis()
    }
    AppCard {
        Text(stringResource(R.string.vpn_record_hint), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = { if (isRunning) ConnectionRecorder.stop() else isVpnOff = !ConnectionRecorder.start(context) },
            modifier = Modifier.fillMaxWidth()
        ) {
            val text = if (isRunning) stringResource(R.string.vpn_record_stop, recording.connections.size)
            else stringResource(R.string.vpn_record_start, ConnectionRecorder.MINUTES)
            Text(text, fontSize = 12.sp)
        }
        when {
            isVpnOff -> Text(stringResource(R.string.vpn_record_off), style = MaterialTheme.typography.bodySmall, color = AppColors.warning)
            !isRunning && recording.startedAtMs > 0L ->
                Text(stringResource(R.string.vpn_record_done, recording.connections.size), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        }
    }
}
