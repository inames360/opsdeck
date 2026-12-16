package com.opsdeck.app.ui.vpn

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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.AI_ONLY_SELECTED_PRESET_PACKAGES
import com.opsdeck.app.vpn.GFW_ONLY_SELECTED_PRESET_PACKAGES
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.VpnSettings

fun LazyListScope.vpnPerAppSectionItems(
    settings: VpnSettings,
    filteredApps: List<InstalledAppItem>,
    selectedPackagesSet: Set<String>,
    isLoadingApps: Boolean,
    appSearchQuery: String,
    onAppSearchQueryChange: (String) -> Unit,
    showSystemApps: Boolean,
    onToggleShowSystemApps: () -> Unit,
    onApplyAiPreset: () -> Unit,
    onApplyGfwPreset: () -> Unit,
    onSelectPerAppMode: (PerAppProxyMode) -> Unit,
    onToggleAppPackage: (packageName: String, checked: Boolean) -> Unit
) {
    item(key = "vpn_apps_header") {
        AppCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Apps, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
                    Text("Per-App Proxy", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onApplyAiPreset,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("AI Apps (${AI_ONLY_SELECTED_PRESET_PACKAGES.size})", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onApplyGfwPreset,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("GFW Preset (${GFW_ONLY_SELECTED_PRESET_PACKAGES.size})", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PerAppProxyMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.perAppMode == mode,
                        onClick = { onSelectPerAppMode(mode) },
                        label = {
                            Text(
                                text = when (mode) {
                                    PerAppProxyMode.ALL_APPS -> "All"
                                    PerAppProxyMode.BYPASS_SELECTED -> "Bypass"
                                    PerAppProxyMode.ONLY_SELECTED -> "Only"
                                },
                                fontSize = 12.sp
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = settings.perAppMode.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary
            )

            if (settings.perAppMode != PerAppProxyMode.ALL_APPS) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = appSearchQuery,
                        onValueChange = onAppSearchQueryChange,
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("Search apps (${selectedPackagesSet.size} selected)", fontSize = 12.sp) }
                    )
                    TextButton(onClick = onToggleShowSystemApps) {
                        Text(if (showSystemApps) "User only" else "+ System", fontSize = 11.sp)
                    }
                }
            }
        }
    }

    if (settings.perAppMode != PerAppProxyMode.ALL_APPS) {
        if (isLoadingApps) {
            item(key = "vpn_apps_loading") {
                Row(
                    modifier = Modifier.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("Loading installed apps…", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
                }
            }
        } else if (filteredApps.isEmpty()) {
            item(key = "vpn_apps_empty") {
                Text(
                    "No apps match the search.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textMuted,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        } else {
            items(items = filteredApps, key = { "app_${it.packageName}" }) { app ->
                val checked = app.packageName in selectedPackagesSet
                // Whole row toggles, so the app name is a 48dp target and TalkBack reads name + state together
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = checked,
                            role = Role.Checkbox,
                            onValueChange = { isChecked -> onToggleAppPackage(app.packageName, isChecked) }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(app.packageName, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = AppColors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
