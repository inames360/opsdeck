package com.opsdeck.app.ui.vpn

import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import androidx.compose.material.icons.filled.SwapHoriz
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
import com.opsdeck.app.ui.components.SwitchRow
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
    lastSwitchReason: String,
    onSelectRule: (VpnServerSwitchRule) -> Unit,
    onSelectCountry: (String) -> Unit,
    onSelectInterval: (VpnAutoCheckInterval) -> Unit,
    onToggleSkipHkCn: (Boolean) -> Unit = {},
    onSelectProbeUrl: (String) -> Unit = {}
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

    var expanded by rememberSaveable { mutableStateOf(false) }
    val expandState = stringResource(if (expanded) R.string.vpn_expanded else R.string.vpn_collapsed)
    AppCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = expandState },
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
                        text = stringResource(R.string.vpn_autoswitch),
                        style = MaterialTheme.typography.titleMedium,
                        color = AppColors.textPrimary
                    )
                    Text(
                        text = stringResource(settings.switchRule.titleRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = AppColors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = AppColors.textSecondary
            )
        }
        if (!expanded) return@AppCard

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
                            text = stringResource(rule.shortRes),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(settings.switchRule.subtitleRes),
            style = MaterialTheme.typography.bodySmall,
            color = AppColors.textSecondary
        )

        if (settings.switchRule.usesCountry) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.vpn_preferred_country),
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
                                fontSize = 12.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    )
                }
            }
        }

        if (settings.switchRule.usesPeriodicCheck) {
            Spacer(Modifier.height(8.dp))
            SwitchRow(
                title = stringResource(R.string.vpn_skip_hkcn),
                subtitle = stringResource(R.string.vpn_skip_hkcn_sub),
                checked = settings.autoSwitchSkipHkCn,
                onCheckedChange = onToggleSkipHkCn
            )
            val untagged = remember(settings.profiles) { VpnServerSwitchEngine.untaggedProfiles(settings.profiles) }
            if (settings.autoSwitchSkipHkCn && untagged.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.vpn_skip_hkcn_untagged, untagged.joinToString(", ") { it.name }),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.warning
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.vpn_auto_latency_test),
                style = MaterialTheme.typography.labelMedium,
                color = AppColors.textPrimary
            )
            Text(
                text = when (selectedInterval) {
                    VpnAutoCheckInterval.NEVER -> stringResource(R.string.vpn_auto_latency_off)
                    VpnAutoCheckInterval.ON_DISCONNECT_ONLY -> stringResource(R.string.vpn_auto_latency_drop)
                    else -> stringResource(R.string.vpn_int_periodic, stringResource(selectedInterval.shortRes))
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
                                text = stringResource(interval.shortRes),
                                fontSize = 12.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.vpn_latency_address),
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
