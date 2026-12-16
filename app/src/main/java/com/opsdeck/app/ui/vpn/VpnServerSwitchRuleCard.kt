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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.VpnAutoCheckInterval
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings

/**
 * 6-rule VPN Server Switching & Real End-to-End Proxy Latency card on the Connect tab.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VpnServerSwitchRuleCard(
    settings: VpnSettings,
    syncedCount: Int,
    isProbingDelays: Boolean,
    lastSwitchReason: String,
    onSelectRule: (VpnServerSwitchRule) -> Unit,
    onSelectCountry: (String) -> Unit,
    onSelectInterval: (VpnAutoCheckInterval) -> Unit,
    onSelectProbeUrl: (String) -> Unit = {},
    onTestAllRealMs: () -> Unit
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
    val countries = remember(settings.profiles) {
        VpnServerSwitchEngine.availableCountries(settings.profiles)
    }
    val selectedInterval = VpnAutoCheckInterval.fromMinutes(settings.autoCheckIntervalMinutes)

    AppCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    Icons.Default.SwapHoriz,
                    contentDescription = null,
                    tint = AppColors.primary,
                    modifier = Modifier.size(18.dp)
                )
                Column {
                    Text(
                        text = "Server Switch Rule",
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    Text(
                        text = settings.switchRule.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = AppColors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            OutlinedButton(
                onClick = onTestAllRealMs,
                enabled = !isProbingDelays && syncedCount > 0,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                if (isProbingDelays) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(5.dp))
                    Text("Testing…", fontSize = 11.sp)
                } else {
                    Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Test Real MS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            VpnServerSwitchRule.entries.forEach { rule ->
                val selected = settings.switchRule == rule
                FilterChip(
                    selected = selected,
                    onClick = { onSelectRule(rule) },
                    label = {
                        Text(
                            text = rule.shortLabel,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = settings.switchRule.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary
        )

        if (settings.switchRule.usesCountry) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Preferred Country",
                style = MaterialTheme.typography.labelMedium,
                color = AppColors.textPrimary
            )
            Spacer(Modifier.height(4.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                countries.forEach { code ->
                    val isSel = settings.preferredCountryCode.equals(code, ignoreCase = true)
                    FilterChip(
                        selected = isSel,
                        onClick = { onSelectCountry(code) },
                        label = {
                            Text(
                                text = VpnServerSwitchEngine.countryDisplayLabel(code),
                                fontSize = 11.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    )
                }
            }
        }

        if (settings.switchRule.usesPeriodicCheck) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Real MS Auto-Test",
                style = MaterialTheme.typography.labelMedium,
                color = AppColors.textPrimary
            )
            Text(
                text = when (selectedInterval) {
                    VpnAutoCheckInterval.NEVER -> "Disabled — only tests when you tap Test Real MS"
                    VpnAutoCheckInterval.ON_DISCONNECT_ONLY -> "Zero periodic tests — probes backups only if current VPN drops"
                    else -> "Real outbound HTTP 204 via proxy (${selectedInterval.label.lowercase()})"
                },
                style = MaterialTheme.typography.labelSmall,
                color = AppColors.textMuted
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
                        onClick = { onSelectInterval(interval) },
                        label = {
                            Text(
                                text = interval.shortLabel,
                                fontSize = 11.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "Real-MS Test Endpoint",
            style = MaterialTheme.typography.labelMedium,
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
                            fontSize = 11.sp,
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
                        text = "Custom",
                        fontSize = 11.sp,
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
                    label = { Text("Custom HTTPS 204/200 URL", fontSize = 11.sp) },
                    placeholder = { Text("https://cp.cloudflare.com/generate_204", fontSize = 11.sp) }
                )
                val isCustomUrlValid = remember(customUrlDraft) {
                    val t = customUrlDraft.trim()
                    val parsed = runCatching { java.net.URI(t) }.getOrNull()
                    val scheme = parsed?.scheme?.lowercase()
                    val host = parsed?.host?.trim().orEmpty()
                    (scheme == "http" || scheme == "https") && host.isNotEmpty() && (host.contains('.') || host.equals("localhost", ignoreCase = true))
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
                    Text("Save", fontSize = 11.sp)
                }
            }
        }

        if (lastSwitchReason.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = lastSwitchReason,
                style = MaterialTheme.typography.labelSmall,
                color = AppColors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
