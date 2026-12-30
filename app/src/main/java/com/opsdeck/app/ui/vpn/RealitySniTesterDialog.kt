package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Radar
import com.opsdeck.app.ui.components.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.RealitySniProbeResult
import com.opsdeck.app.vpn.RealitySniTester
import kotlinx.coroutines.launch

/**
 * Interactive dialog for testing user-supplied REALITY borrowed SNIs (TLS 1.3 + HTTP/2 + RTT)
 * directly from the phone's current network, with optional 1-tap App + Server (SSH) push.
 */
@Composable
fun RealitySniTesterDialog(
    initialCustomDomains: String = "",
    targetHostname: String = "",
    actionLabel: String = "Select",
    onApplyAppAndServer: (suspend (String) -> Result<String>)? = null,
    onSelectDomain: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var customInput by remember { mutableStateOf(initialCustomDomains) }
    var isTesting by remember { mutableStateOf(false) }
    var isPushingServer by remember { mutableStateOf(false) }
    var pushStatusMsg by remember { mutableStateOf<String?>(null) }
    var pushWasError by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<RealitySniProbeResult>>(emptyList()) }
    var isDomainMissing by remember { mutableStateOf(false) }

    var probeJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun runProbe() {
        // A newer request replaces the running probe instead of being ignored
        probeJob?.cancel()
        val all = customInput.split(",", "\n", " ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (all.isEmpty()) {
            results = emptyList()
            isTesting = false
            isDomainMissing = true
            return
        }
        probeJob = scope.launch {
            isTesting = true
            isDomainMissing = false
            results = emptyList()
            try {
                results = RealitySniTester.probeCandidates(all)
                // Every domain gets a result, so there was none in the text
                isDomainMissing = results.isEmpty()
            } finally {
                if (probeJob == coroutineContext[kotlinx.coroutines.Job]) isTesting = false
            }
        }
    }

    LaunchedEffect(Unit) { if (customInput.isNotBlank()) runProbe() }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Radar, contentDescription = null, tint = AppColors.primary) },
        title = {
            Text(
                if (targetHostname.isNotBlank()) "SNI Tester · $targetHostname" else "REALITY SNI Health Tester"
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (onApplyAppAndServer != null) {
                        "Tap a domain to $actionLabel. Tap VPS to set it on the server and in this app."
                    } else {
                        "Probes TLS 1.3 + HTTP/2 (h2) latency from your phone. Tap any green domain to $actionLabel."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = customInput,
                        onValueChange = { customInput = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("Candidate SNI(s)", fontSize = 12.sp) },
                        placeholder = { Text("www.example.com, www.example.org", fontSize = 12.sp) }
                    )
                    Button(
                        onClick = { runProbe() },
                        enabled = !isTesting,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = AppColors.onStatus)
                        } else {
                            Text("Test", fontSize = 12.sp)
                        }
                    }
                }

                if (isDomainMissing) {
                    Text(
                        text = "Enter a domain such as www.example.com",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppColors.danger
                    )
                }

                pushStatusMsg?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (pushWasError) AppColors.danger else AppColors.success
                    )
                }

                Spacer(Modifier.height(2.dp))
                if (isTesting && results.isEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Probing TLS 1.3 + H2 endpoints…", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 310.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(results, key = { it.domain }) { item ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = item.reachable && !isPushingServer) { onSelectDomain(item.domain) },
                                shape = RoundedCornerShape(10.dp),
                                color = AppColors.surface,
                                border = BorderStroke(
                                    1.dp,
                                    if (item.isRecommended) AppColors.success.copy(alpha = 0.5f) else AppColors.outline
                                )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.domain,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = AppColors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (item.reachable) {
                                                buildString {
                                                    append(item.tlsProtocol.ifBlank { "TLS" })
                                                    if (item.alpnProtocol.isNotBlank()) append(" · ${item.alpnProtocol}")
                                                    if (item.certIssuer.isNotBlank()) append(" · ${item.certIssuer.take(18)}")
                                                }
                                            } else {
                                                item.error.ifBlank { "Unreachable" }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (item.reachable) AppColors.textSecondary else AppColors.danger,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        StatusChip(
                                            text = if (item.reachable) "${item.rttMs}ms" else "Fail",
                                            level = when {
                                                item.isRecommended -> StatusLevel.OK
                                                item.reachable -> StatusLevel.WARNING
                                                else -> StatusLevel.CRITICAL
                                            }
                                        )
                                        if (onApplyAppAndServer != null && item.reachable) {
                                            OutlinedButton(
                                                onClick = {
                                                    if (isPushingServer) return@OutlinedButton
                                                    scope.launch {
                                                        isPushingServer = true
                                                        pushStatusMsg = "Updating ${targetHostname.ifBlank { "VPS" }} Xray config to ${item.domain}…"
                                                        pushWasError = false
                                                        try {
                                                            val res = onApplyAppAndServer(item.domain)
                                                            res.onSuccess { okMsg ->
                                                                pushStatusMsg = okMsg
                                                                pushWasError = false
                                                                onSelectDomain(item.domain)
                                                            }.onFailure { err ->
                                                                pushStatusMsg = err.message ?: "Server update failed"
                                                                pushWasError = true
                                                            }
                                                        } finally {
                                                            isPushingServer = false
                                                        }
                                                    }
                                                },
                                                enabled = !isPushingServer,
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Icon(Icons.Default.CloudUpload, contentDescription = "Sync to server", modifier = Modifier.size(12.dp))
                                                Spacer(Modifier.width(3.dp))
                                                Text("VPS", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
