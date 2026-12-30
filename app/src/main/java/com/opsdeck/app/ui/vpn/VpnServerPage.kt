package com.opsdeck.app.ui.vpn

import com.opsdeck.app.ui.components.SectionTitle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Sync
import com.opsdeck.app.ui.components.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opsdeck.app.R
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.CappedFontScale
import com.opsdeck.app.ui.components.ChoiceRow
import com.opsdeck.app.ui.components.SegmentedChoice
import com.opsdeck.app.ui.components.SwitchRow
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.MainServerUse
import com.opsdeck.app.vpn.ParsedVlessConfig
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.VpnRoutingMode
import com.opsdeck.app.vpn.VpnServerChooser
import com.opsdeck.app.vpn.VpnServerSwitchEngine
import com.opsdeck.app.vpn.VpnServerSwitchRule
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.withChooser

/** What the rows of the Server page show besides the settings. */
internal data class VpnServerPageState(
    val parsedUrisById: Map<String, ParsedVlessConfig?>,
    val syncingProfileIds: Set<String>,
    val isTestingSpeed: Boolean,
    /** Server the tunnel uses right now, or null. */
    val runningProfileId: String?,
    val lastSwitchReason: String,
    /** Null while it is not known. */
    val mainUse: MainServerUse? = null
)

/** Everything a server row or its menu can do. */
internal class VpnServerActions(
    val onPick: (VpnProfile) -> Unit,
    val onEdit: (VpnProfile) -> Unit,
    val onShare: (VpnProfile) -> Unit,
    val onSync: (VpnProfile, FleetNode) -> Unit,
    val onSelectRouting: (VpnProfile, VpnRoutingMode?) -> Unit,
    val onRemove: (VpnProfile) -> Unit
)

internal fun LazyListScope.vpnServerPageItems(
    settings: VpnSettings,
    state: VpnServerPageState,
    findLinkedNode: (VpnProfile) -> FleetNode?,
    actions: VpnServerActions,
    onChangeRule: (VpnSettings) -> Unit,
    onTestSpeed: () -> Unit,
    onAddServer: () -> Unit,
    onOpenRoutes: () -> Unit = {}
) {
    if (settings.profiles.isEmpty()) {
        item(key = "vpn_servers_empty") {
            AppCard {
                Text(stringResource(R.string.vpn_servers_empty), style = MaterialTheme.typography.bodyMedium, color = AppColors.textSecondary)
                Button(onClick = onAddServer, modifier = Modifier.padding(top = 12.dp)) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.vpn_add_server))
                }
            }
        }
        return
    }

    val mainUse = state.mainUse
    if (mainUse != null && mainUse != MainServerUse.Everything) {
        item(key = "vpn_main_use") { MainServerUseCard(mainUse, onOpenRoutes) }
    }

    item(key = "vpn_chooser") { VpnServerChooserCard(settings, state.lastSwitchReason, onChangeRule) }

    item(key = "vpn_servers_header") {
        val canTest = state.parsedUrisById.values.any { it != null }
        SectionTitle(stringResource(R.string.vpn_servers_title, settings.profiles.size), Modifier.padding(top = 8.dp)) {
            TextButton(onClick = onTestSpeed, enabled = canTest && !state.isTestingSpeed) {
                if (state.isTestingSpeed) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (state.isTestingSpeed) R.string.vpn_testing else R.string.vpn_test_latency))
            }
        }
    }

    itemsIndexed(items = settings.profiles, key = { _, it -> "vpn_server_${it.id}" }, contentType = { _, _ -> "vpn_server" }) { index, profile ->
        // Ads only uses no server, so none is marked in that mode
        val isUserChoice = VpnServerChooser.of(settings.switchRule) == VpnServerChooser.USER
        val isMarked = if (state.runningProfileId != null) profile.id == state.runningProfileId
        else !settings.adBlockOnlyMode && isUserChoice && profile.id == settings.activeProfile?.id
        // A backup took over: the page still says which server the user chose
        val isOnBackup = isUserChoice && state.runningProfileId != null && settings.activeProfile?.let { it.id != state.runningProfileId } == true
        VpnServerRow(
            roleLabel = when {
                profile.id == state.runningProfileId -> mainServerUseText(state.mainUse)
                    ?: stringResource(if (isOnBackup) R.string.vpn_server_backup_in_use else R.string.vpn_server_in_use)
                isOnBackup && profile.id == settings.activeProfile?.id -> stringResource(R.string.vpn_server_your_choice)
                else -> null
            },
            profile = profile,
            parsed = state.parsedUrisById[profile.id],
            linkedNode = findLinkedNode(profile),
            isMarked = isMarked,
            isRunning = profile.id == state.runningProfileId,
            isSyncing = profile.id in state.syncingProfileIds,
            actions = actions,
            modifier = Modifier.clip(groupedRowShape(index, settings.profiles.size))
        )
    }
}

/** Why the server chosen on this page does little or nothing now, and where to change that. */
@Composable
private fun MainServerUseCard(use: MainServerUse, onOpenRoutes: () -> Unit) {
    AppCard(modifier = Modifier.padding(bottom = 8.dp), contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp)) {
        Text(mainServerUseReason(use).orEmpty(), style = MaterialTheme.typography.bodyMedium, color = AppColors.textPrimary)
        TextButton(onClick = onOpenRoutes, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.vpn_main_change)) }
    }
}

/** Three choices and the one switch that belongs to the current choice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VpnServerChooserCard(settings: VpnSettings, lastSwitchReason: String, onChange: (VpnSettings) -> Unit) {
    val chooser = VpnServerChooser.of(settings.switchRule)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // One row, so the servers themselves are on the first screen
        AppCard {
            Text(stringResource(R.string.vpn_chooser_title), style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary)
            SegmentedChoice(
                options = VpnServerChooser.entries,
                selected = chooser,
                label = { stringResource(it.titleRes) },
                onSelect = { onChange(settings.withChooser(it)) },
                modifier = Modifier.fillMaxWidth()
            )
            Text(stringResource(chooser.hintRes), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
        }
        if (chooser == VpnServerChooser.COUNTRY) {
            val countries = remember(settings.profiles) {
                VpnServerSwitchEngine.availableCountries(settings.profiles).filter { it != VpnServerSwitchEngine.COUNTRY_UNKNOWN }
            }
            if (countries.isEmpty()) {
                Text(
                    text = stringResource(R.string.vpn_country_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.warning,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                countries.forEach { code ->
                    FilterChip(
                        selected = settings.preferredCountryCode.equals(code, ignoreCase = true),
                        onClick = { onChange(settings.copy(preferredCountryCode = code)) },
                        label = { Text(countryName(code)) }
                    )
                }
            }
        }
        AppCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
            SwitchRow(
                title = stringResource(chooser.switchTitleRes),
                subtitle = stringResource(chooser.switchHintRes),
                checked = VpnServerChooser.isSwitchOn(settings.switchRule),
                onCheckedChange = { on -> onChange(settings.copy(switchRule = chooser.rule(on))) },
                modifier = Modifier.padding(vertical = 4.dp),
                titleStyle = MaterialTheme.typography.titleSmall
            )
            // Also applies to a backup server
            if (settings.switchRule != VpnServerSwitchRule.MANUAL_STRICT) {
                SwitchRow(
                    title = stringResource(R.string.vpn_skip_hkcn),
                    subtitle = stringResource(R.string.vpn_skip_hkcn_sub),
                    checked = settings.autoSwitchSkipHkCn,
                    onCheckedChange = { on -> onChange(settings.copy(autoSwitchSkipHkCn = on)) },
                    modifier = Modifier.padding(vertical = 4.dp),
                    titleStyle = MaterialTheme.typography.titleSmall
                )
                val untagged = remember(settings.profiles) { VpnServerSwitchEngine.untaggedProfiles(settings.profiles) }
                if (settings.autoSwitchSkipHkCn && untagged.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.vpn_skip_hkcn_untagged, untagged.joinToString(", ") { it.name }),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.warning,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
            }
        }
        if (lastSwitchReason.isNotBlank()) {
            Text(
                text = lastSwitchReason,
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

@Composable
private fun VpnServerRow(
    /** "In use", "Backup in use" or "Your choice"; null for the other servers. */
    roleLabel: String?,
    profile: VpnProfile,
    parsed: ParsedVlessConfig?,
    linkedNode: FleetNode?,
    isMarked: Boolean,
    isRunning: Boolean,
    isSyncing: Boolean,
    actions: VpnServerActions,
    modifier: Modifier = Modifier
) {
    var pickingRouting by remember { mutableStateOf(false) }
    if (pickingRouting) {
        VpnServerRoutingDialog(profile, onSelect = { actions.onSelectRouting(profile, it) }, onDismiss = { pickingRouting = false })
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(AppColors.surface)
            .background(if (isMarked) AppColors.primary.copy(alpha = 0.12f) else Color.Transparent),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 62.dp)
                .selectable(selected = isMarked, role = Role.RadioButton) { actions.onPick(profile) }
                .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            CountryBadge(VpnServerSwitchEngine.inferCountryCode(profile))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = profile.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = AppColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = serverSummary(profile, parsed, roleLabel, hasNode = linkedNode != null),
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        isRunning -> AppColors.primary
                        parsed == null -> AppColors.warning
                        else -> AppColors.textSecondary
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (parsed != null) VpnLatencyText(profile)
        }
        if (parsed == null && linkedNode != null) {
            OutlinedButton(
                onClick = { actions.onSync(profile, linkedNode) },
                enabled = !isSyncing,
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.padding(start = 8.dp)
            ) { Text(stringResource(R.string.vpn_sync)) }
        }
        VpnServerMenu(
            profile = profile,
            isSyncing = isSyncing,
            onEdit = { actions.onEdit(profile) },
            onShare = if (parsed != null) ({ actions.onShare(profile) }) else null,
            onSync = linkedNode?.let { node -> { actions.onSync(profile, node) } },
            onRouting = { pickingRouting = true },
            onRemove = { actions.onRemove(profile) }
        )
    }
}

@Composable
private fun CountryBadge(code: String) {
    Box(
        modifier = Modifier
            .size(width = 38.dp, height = 28.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(AppColors.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        CappedFontScale {
            Text(
                text = if (code == VpnServerSwitchEngine.COUNTRY_UNKNOWN) "–" else code.take(3),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = AppColors.textPrimary,
                maxLines = 1
            )
        }
    }
}

/** "In use · VLESS · REALITY", plus what makes this server different from the others. */
@Composable
private fun serverSummary(profile: VpnProfile, parsed: ParsedVlessConfig?, roleLabel: String?, hasNode: Boolean): String {
    if (parsed == null) return stringResource(if (hasNode) R.string.vpn_server_needs_sync else R.string.vpn_server_no_link)
    val security = if (parsed.protocol == "shadowsocks") parsed.method else parsed.security
    return listOfNotNull(
        roleLabel,
        parsed.protocol.uppercase(),
        security.uppercase().takeIf { it.isNotBlank() && it != "NONE" },
        if (profile.cfOverrideBadgeLabel(defaultPort = parsed.port) != null) "CDN" else null,
        if (profile.routingModeOverride != null) stringResource(R.string.vpn_server_own_routing) else null
    ).joinToString(" · ")
}

@Composable
private fun VpnServerMenu(
    profile: VpnProfile,
    isSyncing: Boolean,
    onEdit: () -> Unit,
    onShare: (() -> Unit)?,
    onSync: (() -> Unit)?,
    onRouting: () -> Unit,
    onRemove: () -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            if (isSyncing) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.vpn_cfg_more, profile.name), tint = AppColors.textSecondary)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun entry(label: String, icon: ImageVector, tint: Color = AppColors.primary, enabled: Boolean = true, action: () -> Unit) {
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
            entry(stringResource(R.string.vpn_menu_edit), Icons.Default.Edit, action = onEdit)
            if (onShare != null) entry(stringResource(R.string.vpn_cfg_menu_qr), Icons.Default.QrCode2, action = onShare)
            if (onSync != null) entry(stringResource(R.string.vpn_cfg_menu_sync), Icons.Default.Sync, enabled = !isSyncing, action = onSync)
            entry(stringResource(R.string.vpn_traffic_title), Icons.Default.Route, action = onRouting)
            entry(stringResource(R.string.vpn_cfg_menu_remove), Icons.Default.Delete, tint = AppColors.danger, action = onRemove)
        }
    }
}

/** Traffic setting of one server. The first option follows the setting on the VPN home. */
@Composable
private fun VpnServerRoutingDialog(profile: VpnProfile, onSelect: (VpnRoutingMode?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.vpn_traffic_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text(stringResource(R.string.vpn_server_routing_hint, profile.name), modifier = Modifier.padding(bottom = 8.dp))
                (listOf<VpnRoutingMode?>(null) + VpnRoutingMode.entries).forEach { mode ->
                    ChoiceRow(
                        title = stringResource(mode?.titleRes ?: R.string.vpn_server_routing_same),
                        subtitle = "",
                        selected = mode == profile.routingModeOverride,
                        onSelect = {
                            if (mode != profile.routingModeOverride) onSelect(mode)
                            onDismiss()
                        }
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.vpn_cancel)) } }
    )
}
