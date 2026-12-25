package com.opsdeck.app.ui.vpn

import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AssistChip
import com.opsdeck.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.opsdeck.app.ui.components.TagChip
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
    onSelectRoutingOverride: (VpnProfile, VpnRoutingMode?) -> Unit,
    onSyncSingleProfile: (VpnProfile, FleetNode) -> Unit,
    onEditProfile: (VpnProfile) -> Unit,
    onRequestDeleteProfile: (VpnProfile) -> Unit
) {
    item(key = "vpn_cfg_header") {
        AppCard {
            SectionHeader(
                title = stringResource(R.string.vpn_cfg_title, settings.profiles.size),
                subtitle = stringResource(R.string.vpn_cfg_subtitle, syncedCount)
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
                    Text(stringResource(R.string.vpn_cfg_add_server), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onSyncAllClick,
                    enabled = !isSyncingAll,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    if (isSyncingAll) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vpn_cfg_syncing), fontSize = 12.sp)
                    } else {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.vpn_cfg_sync_all), fontSize = 12.sp)
                    }
                }
                OutlinedButton(
                    onClick = onScanQrCameraClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.vpn_cfg_scan_qr), fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onScanQrGalleryClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.vpn_cfg_qr_image), fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onOpenSniTesterClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.vpn_cfg_sni_test), fontSize = 12.sp)
                }
                // Only offered when this build bundles built-in servers (seed); the count comes from the seed
                val builtInServerCount = remember { com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES.size }
                if (builtInServerCount > 0) TextButton(
                    onClick = onRestoreFleetClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.vpn_cfg_restore, builtInServerCount), fontSize = 12.sp)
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
                    label = { Text(stringResource(R.string.vpn_cfg_import_uri), fontSize = 12.sp) },
                    placeholder = { Text("vless:// · vmess:// · trojan:// · ss://", fontSize = 12.sp) }
                )
                OutlinedButton(
                    onClick = onQuickImportUri,
                    enabled = importUriInput.isNotBlank()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.adb_add))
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
                    label = { Text(stringResource(R.string.vpn_cfg_sub_url), fontSize = 12.sp) },
                    placeholder = { Text("https://example.com/sub", fontSize = 12.sp) }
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
                        Text(stringResource(R.string.vpn_cfg_import), fontSize = 12.sp)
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
                    text = if (builtInCount > 0) stringResource(R.string.vpn_cfg_empty_seed, builtInCount) else stringResource(R.string.vpn_cfg_empty),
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
                                stringResource(R.string.vpn_cfg_row_fleet, profile.nodeHostname)
                            } else {
                                stringResource(R.string.vpn_cfg_row_no_uri)
                            }
                            Text(
                                text = endpointSummary,
                                style = AppTextStyles.mono,
                                fontSize = 12.sp,
                                color = AppColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val cfBadge = profile.cfOverrideBadgeLabel(defaultPort = parsed?.port ?: 443)
                            if (cfBadge != null) {
                                Spacer(Modifier.height(4.dp))
                                TagChip(text = cfBadge)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            VpnLatencyChip(profile)
                            if (parsed == null) StatusChip(text = stringResource(R.string.vpn_cfg_needs_sync), level = StatusLevel.WARNING)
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
                            label = { Text(if (isSelected) stringResource(R.string.vpn_cfg_active) else stringResource(R.string.vpn_cfg_use), fontSize = 12.sp) }
                        )
                        RoutingOverrideChip(profile = profile, onSelect = { mode -> onSelectRoutingOverride(profile, mode) })
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { onEditProfile(profile) }) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = stringResource(R.string.vpn_cfg_edit, profile.name),
                                tint = AppColors.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        ProfileOverflowMenu(
                            name = profile.name,
                            isSyncing = isRowSyncing,
                            onSync = linkedNode?.let { node -> { onSyncSingleProfile(profile, node) } },
                            onShowQr = if (parsed != null) ({ onShowProfileQr(profile) }) else null,
                            onDelete = { onRequestDeleteProfile(profile) }
                        )
                    }
                }
            }
        }
    }
}

/** Routing of one server: "Auto" follows the setting on Connect, anything else applies to this server only. */
@Composable
private fun RoutingOverrideChip(profile: VpnProfile, onSelect: (VpnRoutingMode?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    @Composable
    fun label(mode: VpnRoutingMode?): String = stringResource(mode?.shortRes ?: R.string.vpn_cfg_auto)
    Box {
        AssistChip(
            onClick = { open = true },
            label = {
                Text(
                    text = stringResource(R.string.vpn_cfg_routing, label(profile.routingModeOverride)),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) }
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            (listOf<VpnRoutingMode?>(null) + VpnRoutingMode.entries).forEach { mode ->
                val isCurrent = mode == profile.routingModeOverride
                DropdownMenuItem(
                    text = { Text(label(mode)) },
                    trailingIcon = if (isCurrent) ({ Icon(Icons.Default.Check, contentDescription = null, tint = AppColors.primary) }) else null,
                    modifier = Modifier.semantics { selected = isCurrent },
                    onClick = {
                        open = false
                        if (!isCurrent) onSelect(mode)
                    }
                )
            }
        }
    }
}

/** Less frequent actions of a server row, so every button keeps a full-size target away from Delete. */
@Composable
private fun ProfileOverflowMenu(
    name: String,
    isSyncing: Boolean,
    onSync: (() -> Unit)?,
    onShowQr: (() -> Unit)?,
    onDelete: () -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            if (isSyncing) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.vpn_cfg_more, name), tint = AppColors.textPrimary)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun entry(label: String, icon: ImageVector, tint: Color, enabled: Boolean = true, action: () -> Unit) {
                DropdownMenuItem(
                    text = { Text(label) },
                    leadingIcon = { Icon(icon, contentDescription = null, tint = tint) },
                    enabled = enabled,
                    onClick = {
                        open = false
                        action()
                    }
                )
            }
            if (onSync != null) entry(stringResource(R.string.vpn_cfg_menu_sync), Icons.Default.Sync, AppColors.primary, !isSyncing, onSync)
            if (onShowQr != null) entry(stringResource(R.string.vpn_cfg_menu_qr), Icons.Default.QrCode2, AppColors.primary, action = onShowQr)
            entry(stringResource(R.string.vpn_cfg_menu_remove), Icons.Default.Delete, AppColors.danger, action = onDelete)
        }
    }
}
