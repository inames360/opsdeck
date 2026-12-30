package com.opsdeck.app.ui.vpn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings

/** How often servers are tested, and which address the test opens. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VpnServerTestsCard(
    settings: VpnSettings,
    onSelectInterval: (VpnAutoCheckInterval) -> Unit,
    onSelectProbeUrl: (String) -> Unit
) {
    val probePresets = remember {
        listOf(
            "Cloudflare 204" to "https://cp.cloudflare.com/generate_204",
            "Google 204" to "https://connectivitycheck.gstatic.com/generate_204"
        )
    }
    val currentUrl = settings.probeTestUrl.ifBlank { VpnServerSwitchEngine.DEFAULT_PROBE_URL }
    val isPresetUrl = probePresets.any { it.second.equals(currentUrl, ignoreCase = true) }
    var showCustomUrlInput by remember(currentUrl) { mutableStateOf(!isPresetUrl) }
    var customUrlDraft by remember(currentUrl) { mutableStateOf(if (isPresetUrl) "" else currentUrl) }
    val selectedInterval = VpnAutoCheckInterval.fromMinutes(settings.autoCheckIntervalMinutes)
    // On the user's own server without a backup there is nothing to compare
    val isUsed = settings.switchRule.usesPeriodicCheck
    AppCard {
        Text(
            text = stringResource(R.string.vpn_auto_latency_test),
            style = MaterialTheme.typography.titleSmall,
            color = AppColors.textPrimary
        )
        Text(
            text = if (!isUsed) stringResource(R.string.vpn_auto_latency_unused) else when (selectedInterval) {
                VpnAutoCheckInterval.NEVER -> stringResource(R.string.vpn_auto_latency_off)
                VpnAutoCheckInterval.ON_DISCONNECT_ONLY -> stringResource(R.string.vpn_auto_latency_drop)
                else -> stringResource(
                    if (settings.switchRule == VpnServerSwitchRule.MANUAL_FAILOVER) R.string.vpn_int_periodic_own else R.string.vpn_int_periodic,
                    stringResource(selectedInterval.shortRes)
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary
        )
        Spacer(Modifier.height(4.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            VpnAutoCheckInterval.entries.forEach { interval ->
                val isSel = selectedInterval == interval
                FilterChip(
                    selected = isSel,
                    enabled = isUsed,
                    onClick = { onSelectInterval(interval) },
                    label = {
                        Text(
                            text = stringResource(interval.shortRes),
                            fontSize = 12.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.vpn_latency_address),
            style = MaterialTheme.typography.titleSmall,
            color = AppColors.textPrimary
        )
        Spacer(Modifier.height(4.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            probePresets.forEach { (label, url) ->
                val isSel = !showCustomUrlInput && currentUrl.equals(url, ignoreCase = true)
                FilterChip(
                    selected = isSel,
                    onClick = {
                        showCustomUrlInput = false
                        onSelectProbeUrl(url)
                    },
                    label = {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }
            FilterChip(
                selected = showCustomUrlInput,
                onClick = { showCustomUrlInput = true },
                label = {
                    Text(
                        text = stringResource(R.string.vpn_custom),
                        fontSize = 12.sp,
                        fontWeight = if (showCustomUrlInput) FontWeight.Bold else FontWeight.Normal
                    )
                }
            )
        }
        if (showCustomUrlInput) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = customUrlDraft,
                    onValueChange = { customUrlDraft = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.vpn_custom_url), fontSize = 12.sp) },
                    placeholder = { Text("https://cp.cloudflare.com/generate_204", fontSize = 12.sp) }
                )
                val isCustomUrlValid = remember(customUrlDraft) {
                    com.opsdeck.app.vpn.XrayConfigBuilder.isValidProbeTestUrl(customUrlDraft)
                }
                OutlinedButton(
                    onClick = {
                        if (isCustomUrlValid) {
                            onSelectProbeUrl(customUrlDraft.trim())
                        }
                    },
                    enabled = isCustomUrlValid,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(stringResource(R.string.vpn_save), fontSize = 12.sp)
                }
            }
        }
    }
}
