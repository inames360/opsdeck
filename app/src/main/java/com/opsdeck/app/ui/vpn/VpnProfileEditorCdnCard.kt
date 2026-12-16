package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.CloudflareEdgeResult
import com.opsdeck.app.vpn.CloudflareEdgeTester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Cloudflare CDN Clean-IP & HTTPS port override card extracted from [VpnProfileEditorDialog].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VpnProfileEditorCdnOverrideCard(
    cdnAddressOverride: String,
    onCdnAddressChange: (String) -> Unit,
    cdnPortOverride: Int,
    onCdnPortChange: (Int) -> Unit,
    portText: String,
    sni: String,
    address: String,
    isTestingCfEdges: Boolean,
    onTestingChange: (Boolean) -> Unit,
    cfEdgeResults: List<CloudflareEdgeResult>,
    onResultsChange: (List<CloudflareEdgeResult>) -> Unit,
    cfEdgeFeedback: String?,
    onFeedbackChange: (String?) -> Unit,
    editorScope: CoroutineScope
) {
    Text(
        text = "CLOUDFLARE CDN CLEAN-IP / PORT OVERRIDE",
        style = MaterialTheme.typography.labelMedium,
        color = AppColors.textSecondary,
        modifier = Modifier.padding(start = 4.dp)
    )
    EditorSectionCard {
        Text(
            text = "Dials a clean Cloudflare edge IP & HTTPS port while keeping TLS SNI and Host pointed at your *.example.com domain.",
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = cdnAddressOverride,
                onValueChange = onCdnAddressChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Clean Edge IP (optional)") },
                placeholder = { Text("e.g. 104.18.x.x or blank = default") }
            )
            OutlinedButton(
                onClick = {
                    if (isTestingCfEdges) return@OutlinedButton
                    val testPort = if (cdnPortOverride in 1..65535) cdnPortOverride else (portText.toIntOrNull() ?: 443)
                    val testSni = sni.trim().ifEmpty { address.trim().ifEmpty { "speed.cloudflare.com" } }
                    val extra = cdnAddressOverride.trim().takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
                    editorScope.launch {
                        onTestingChange(true)
                        onFeedbackChange("Probing Cloudflare edge IPs on port $testPort…")
                        try {
                            val hits = CloudflareEdgeTester.probeEdgeIps(
                                port = testPort,
                                sniHost = testSni,
                                extraCandidates = extra
                            ).filter { it.reachable }.take(6)
                            onResultsChange(hits)
                            val best = hits.firstOrNull()
                            if (best != null) {
                                onCdnAddressChange(best.ip)
                                onFeedbackChange("Found ${hits.size} fast IP(s) on :$testPort · selected ${best.ip} (${best.rttMs}ms)")
                            } else {
                                onFeedbackChange("No reachable Cloudflare IPs on port $testPort — try 443, 2083, or 8443")
                            }
                        } finally {
                            onTestingChange(false)
                        }
                    }
                },
                enabled = !isTestingCfEdges,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                if (isTestingCfEdges) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Text("Find Fast IP", fontSize = 11.sp)
                }
            }
        }
        cfEdgeFeedback?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.labelSmall,
                color = if (cfEdgeResults.isEmpty() && !isTestingCfEdges) AppColors.warning else AppColors.success
            )
        }
        if (cfEdgeResults.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                cfEdgeResults.forEach { hit ->
                    FilterChip(
                        selected = cdnAddressOverride.trim() == hit.ip,
                        onClick = { onCdnAddressChange(hit.ip) },
                        label = { Text("${hit.ip} · ${hit.rttMs}ms", fontSize = 11.sp) }
                    )
                }
            }
        }
        Text("Cloudflare HTTPS Port", style = MaterialTheme.typography.labelSmall, color = AppColors.textSecondary)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilterChip(
                selected = cdnPortOverride == 0,
                onClick = { onCdnPortChange(0) },
                label = { Text("Default", fontSize = 11.sp) }
            )
            CloudflareEdgeTester.CLOUDFLARE_HTTPS_PORTS.forEach { cfPort ->
                FilterChip(
                    selected = cdnPortOverride == cfPort,
                    onClick = { onCdnPortChange(cfPort) },
                    label = { Text("$cfPort", fontSize = 11.sp) }
                )
            }
        }
    }
}
