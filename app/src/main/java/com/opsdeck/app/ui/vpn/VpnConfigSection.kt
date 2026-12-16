package com.opsdeck.app.ui.vpn

import androidx.compose.runtime.remember
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.SectionHeader
import com.opsdeck.app.ui.components.StatusChip
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnSettings

@OptIn(ExperimentalLayoutApi::class)
fun LazyListScope.vpnConfigSectionItems(
    settings: VpnSettings,
    syncedCount: Int,
    parsedUrisById: Map<String, ParsedVlessConfig?>,
    syncingProfileIds: Set<String>,
    isSyncingAll: Boolean,
    importUriInput: String,
    onImportUriInputChange: (String) -> Unit,
    onQuickImportUri: () -> Unit,
    subscriptionUrlInput: String = "",
    onSubscriptionUrlInputChange: (String) -> Unit = {},
    isImportingSubscription: Boolean = false,
    onImportSubscriptionClick: () -> Unit = {},
    onShowProfileQr: (VpnProfile) -> Unit = {},
    onScanQrCameraClick: () -> Unit = {},
    onScanQrGalleryClick: () -> Unit = {},
    onOpenSniTesterClick: () -> Unit = {},
    onAddServerClick: () -> Unit,
    onSyncAllClick: () -> Unit,
    onRestoreFleetClick: () -> Unit,
    findLinkedNode: (VpnProfile) -> FleetNode?,
    onSelectProfile: (VpnProfile) -> Unit,
    onCycleRoutingOverride: (VpnProfile) -> Unit,
    onSyncSingleProfile: (VpnProfile, FleetNode) -> Unit,
    onEditProfile: (VpnProfile) -> Unit,
    onRequestDeleteProfile: (VpnProfile) -> Unit
) {
    item(key = "vpn_cfg_header") {
        AppCard {
            SectionHeader(
                title = "VPN Config (${settings.profiles.size} servers)",
                subtitle = "$syncedCount synced · Add new, edit existing, remove old, or sync live VLESS keys via SSH"
            )
            Spacer(Modifier.height(10.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onAddServerClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppColors.primary,
                        contentColor = AppColors.onStatus
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Server", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onSyncAllClick,
                    enabled = !isSyncingAll,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    if (isSyncingAll) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Syncing…", fontSize = 12.sp)
                    } else {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sync All (SSH)", fontSize = 12.sp)
                    }
                }
                OutlinedButton(
                    onClick = onScanQrCameraClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Scan QR", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onScanQrGalleryClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("QR Image", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onOpenSniTesterClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("SNI Test", fontSize = 12.sp)
                }
                // Only offered when this build bundles built-in servers (seed); the count comes from the seed
                val builtInServerCount = remember { com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES.size }
                if (builtInServerCount > 0) TextButton(
                    onClick = onRestoreFleetClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Restore $builtInServerCount Fleet", fontSize = 12.sp)
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = importUriInput,
                    onValueChange = onImportUriInputChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("Import vless/vmess/trojan/ss URI", fontSize = 12.sp) },
                    placeholder = { Text("vless:// · vmess:// · trojan:// · ss://", fontSize = 11.sp) }
                )
                OutlinedButton(
                    onClick = onQuickImportUri,
                    enabled = importUriInput.isNotBlank()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("Add")
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = subscriptionUrlInput,
                    onValueChange = onSubscriptionUrlInputChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("Subscription URL (Base64 / plain)", fontSize = 12.sp) },
                    placeholder = { Text("https://example.com/sub", fontSize = 11.sp) }
                )
                OutlinedButton(
                    onClick = onImportSubscriptionClick,
                    enabled = subscriptionUrlInput.isNotBlank() && !isImportingSubscription
                ) {
                    if (isImportingSubscription) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sub", fontSize = 12.sp)
                    }
                }
            }
        }
    }

    if (settings.profiles.isEmpty()) {
        item(key = "vpn_cfg_empty") {
            // Read once: the getter re-parses (or re-looks-up) the bundled seed on every call
            val builtInCount = remember { com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES.size }
            AppCard {
                Text(
                    text = if (builtInCount > 0) "No VPN servers configured yet. Tap \"Restore $builtInCount Fleet\" to link the built-in VPN servers or \"Add Server\" to create a custom profile." else "No VPN servers configured yet. Tap \"Add Server\", paste a share link or import a subscription.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
            }
        }
    } else {
        items(items = settings.profiles, key = { "vpn_cfg_${it.id}" }) { profile ->
            val isSelected = profile.id == settings.activeProfile?.id
            val parsed = parsedUrisById[profile.id]
            val linkedNode = findLinkedNode(profile)
            val isRowSyncing = profile.id in syncingProfileIds
            val effRouting = settings.effectiveRoutingMode(profile)

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = AppColors.surface,
                border = BorderStroke(
                    width = if (isSelected) 1.5.dp else 1.dp,
                    color = if (isSelected) AppColors.primary.copy(alpha = 0.65f) else AppColors.outline
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = profile.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                color = AppColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val endpointSummary = if (parsed != null) {
                                "${parsed.protocol.uppercase()} · ${parsed.address}:${parsed.port} · ${if (parsed.protocol == "shadowsocks") parsed.method.uppercase() else parsed.security.uppercase()}"
                            } else if (profile.nodeHostname.isNotBlank()) {
                                "Fleet node: ${profile.nodeHostname} · Tap Sync SSH or Edit"
                            } else {
                                "No vless:// URI · Tap Edit to configure"
                            }
                            Text(
                                text = endpointSummary,
                                style = AppTextStyles.mono,
                                fontSize = 11.sp,
                                color = AppColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val cfBadge = profile.cfOverrideBadgeLabel(defaultPort = parsed?.port ?: 443)
                            if (cfBadge != null) {
                                Spacer(Modifier.height(4.dp))
                                StatusChip(text = cfBadge, level = StatusLevel.OK)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (profile.lastRealDelayMs > 0L) {
                                StatusChip(
                                    text = "${profile.lastRealDelayMs} ms",
                                    level = when {
                                        profile.lastRealDelayMs < 180L -> StatusLevel.OK
                                        profile.lastRealDelayMs < 350L -> StatusLevel.WARNING
                                        else -> StatusLevel.CRITICAL
                                    }
                                )
                            } else if (profile.lastRealDelayMs == com.opsdeck.app.vpn.VpnServerSwitchEngine.DELAY_UNREACHABLE) {
                                StatusChip(text = "Timeout", level = StatusLevel.CRITICAL)
                            }
                            StatusChip(
                                text = if (parsed != null) "Synced" else "Needs Sync",
                                level = if (parsed != null) StatusLevel.OK else StatusLevel.WARNING
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectProfile(profile) },
                            label = { Text(if (isSelected) "Active" else "Use", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = effRouting == VpnRoutingMode.GLOBAL_NO_ROUTING,
                            onClick = { onCycleRoutingOverride(profile) },
                            label = {
                                Text(
                                    text = when (profile.routingModeOverride) {
                                        VpnRoutingMode.GLOBAL_NO_ROUTING -> "No Route"
                                        VpnRoutingMode.BYPASS_LAN_AND_PRIVATE -> "Split LAN"
                                        VpnRoutingMode.BYPASS_LAN_AND_CN -> "LAN + CN"
                                        null -> "Auto"
                                    },
                                    fontSize = 11.sp
                                )
                            }
                        )
                        Spacer(Modifier.weight(1f))
                        if (linkedNode != null) {
                            IconButton(
                                onClick = { onSyncSingleProfile(profile, linkedNode) },
                                enabled = !isRowSyncing,
                                modifier = Modifier.size(34.dp)
                            ) {
                                if (isRowSyncing) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        Icons.Default.Sync,
                                        contentDescription = "Sync ${profile.name} via SSH",
                                        tint = AppColors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                        if (parsed != null) {
                            IconButton(
                                onClick = { onShowProfileQr(profile) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.QrCode2,
                                    contentDescription = "Share ${profile.name} QR",
                                    tint = AppColors.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = { onEditProfile(profile) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "Edit ${profile.name}",
                                tint = AppColors.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { onRequestDeleteProfile(profile) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Remove ${profile.name}",
                                tint = AppColors.danger,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
