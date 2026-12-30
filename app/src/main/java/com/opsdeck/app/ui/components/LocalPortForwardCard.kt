package com.opsdeck.app.ui.components

import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.VpnKey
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshPortForwardManager
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import kotlinx.coroutines.launch

/**
 * Compact 1-tap local SSH port-forwarding (-L) card for [NodeDetailSheet].
 * Opens loopback tunnels to role-specific web UIs (configured port-forward presets, e.g. LiteLLM or Ollama)
 * over the pooled SSH session without exposing public ports.
 */
@Composable
fun LocalPortForwardCard(node: FleetNode) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current
    val tunnels = remember(context) { AppContainer.get(context).ssh.tunnels }
    val activeList by tunnels.activeForwards.collectAsStateWithLifecycle()
    // While STARTED (foreground), re-check tunnels every few seconds and drop ones whose SSH session died
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasActiveForwards = activeList.isNotEmpty()
    androidx.compose.runtime.LaunchedEffect(lifecycleOwner, hasActiveForwards) {
        if (!hasActiveForwards) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                tunnels.pruneDisconnected()
                kotlinx.coroutines.delay(5_000)
            }
        }
    }
    val catalogRevision by com.opsdeck.app.config.AppCatalog.revision.collectAsStateWithLifecycle()
    val presets = remember(node.hostname, node.roles, catalogRevision) { SshPortForwardManager.presetsForNode(node) }
    var busyPresetPort by remember { mutableStateOf<Int?>(null) }

    AppCard {
        Text(
            text = "Local SSH Tunnels (-L)",
            style = MaterialTheme.typography.titleSmall,
            color = AppColors.textPrimary
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "Forward remote loopback ports securely to 127.0.0.1 on this phone.",
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary
        )
        Spacer(Modifier.height(8.dp))

        presets.forEach { preset ->
            val id = "${node.hostname}:${preset.remoteHost}:${preset.remotePort}"
            val active = activeList.find { it.id == id }
            val isBusy = busyPresetPort == preset.remotePort

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${preset.label} (:${preset.remotePort})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppColors.textPrimary
                    )
                    Text(
                        text = active?.localUrl ?: "Stopped",
                        style = AppTextStyles.mono,
                        color = if (active != null) AppColors.success else AppColors.textMuted
                    )
                }

                if (active != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, active.localUrl.toUri())
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }.onFailure {
                                    messenger.notify(context, "Open ${active.localUrl} in browser", FeedbackLevel.INFO)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Open", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                tunnels.stopForward(active.id)
                                messenger.notify(context, "Closed tunnel ${active.label}", FeedbackLevel.INFO)
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            if (busyPresetPort != null) return@OutlinedButton
                            scope.launch {
                                busyPresetPort = preset.remotePort
                                val res = tunnels.startForward(node, preset)
                                busyPresetPort = null
                                res.onSuccess { fwd ->
                                    messenger.notify(context, "Tunnel ready: ${fwd.localUrl}", FeedbackLevel.SUCCESS)
                                }.onFailure { err ->
                                    messenger.notify(context, "Tunnel failed: ${err.localizedMessage ?: "SSH error"}", FeedbackLevel.ERROR)
                                }
                            }
                        },
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.VpnKey, contentDescription = null, modifier = Modifier.size(14.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                        Text("Start", fontSize = 12.sp)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
