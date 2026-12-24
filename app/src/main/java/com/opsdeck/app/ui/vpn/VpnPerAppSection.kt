package com.opsdeck.app.ui.vpn

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.CustomPerAppPreset
import com.opsdeck.app.vpn.PerAppPreset
import com.opsdeck.app.vpn.PerAppPresetApplyMode
import com.opsdeck.app.vpn.PerAppPresetApplyResult
import com.opsdeck.app.vpn.PerAppPresets
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.resolveInstalledPresetPackages

@Stable
internal class VpnPerAppController {
    var appSearchQuery by mutableStateOf("")
    var showSystemApps by mutableStateOf(false)
    var showSelectedOnly by mutableStateOf(false)
    var presetApplyMode by mutableStateOf(PerAppPresetApplyMode.REPLACE)
    var showSavePresetDialog by mutableStateOf(false)
    var confirmDeletePreset by mutableStateOf<CustomPerAppPreset?>(null)
    var confirmClearSelected by mutableStateOf(false)
}

internal fun LazyListScope.vpnPerAppSectionItems(
    uiState: VpnUiState,
    controller: VpnPerAppController,
    vpnViewModel: VpnViewModel,
    context: Context,
    messenger: AppMessenger?
) {
    val settings = uiState.settings
    val selectedPackagesSet = settings.selectedAppPackages.toSet()
    val installedPackagesSet = uiState.installedApps.map { it.packageName }.toSet()
    val q = controller.appSearchQuery.trim()
    val filteredApps = uiState.installedApps
        .filter { app ->
            (!controller.showSelectedOnly || app.packageName in selectedPackagesSet) &&
                (controller.showSystemApps || !app.isSystem || app.packageName in selectedPackagesSet) &&
                (q.isEmpty() || app.label.contains(q, ignoreCase = true) || app.packageName.contains(q, ignoreCase = true))
        }
        .sortedByDescending { it.packageName in selectedPackagesSet }
    val persistPerApp: (VpnSettings, Boolean) -> Unit = { updated, markDirty ->
        vpnViewModel.persistSettings(updated, markDirtyIfConnected = markDirty)
    }
    val notifyPerApp: (String, FeedbackLevel) -> Unit = { msg, lvl -> messenger.notify(context, msg, lvl) }
    vpnPerAppSectionItems(
        settings = settings,
        installedApps = uiState.installedApps,
        filteredApps = filteredApps,
        selectedPackagesSet = selectedPackagesSet,
        installedPackagesSet = installedPackagesSet,
        isLoadingApps = uiState.isLoadingApps,
        appSearchQuery = controller.appSearchQuery,
        onAppSearchQueryChange = { controller.appSearchQuery = it },
        showSystemApps = controller.showSystemApps,
        onToggleShowSystemApps = { controller.showSystemApps = !controller.showSystemApps },
        showSelectedOnly = controller.showSelectedOnly,
        onToggleShowSelectedOnly = { controller.showSelectedOnly = !controller.showSelectedOnly },
        presetApplyMode = controller.presetApplyMode,
        onSelectPresetApplyMode = { controller.presetApplyMode = it },
        onApplyPreset = { preset ->
            applyBuiltInPerAppPresetAction(
                preset, settings, installedPackagesSet, controller.presetApplyMode,
                context.packageName, persistPerApp, notifyPerApp
            )
        },
        onAddMissingAiApps = { missing ->
            addMissingAiAppsAction(missing, settings, context.packageName, persistPerApp, notifyPerApp)
        },
        onApplyCustomPreset = { customPreset ->
            applyCustomPerAppPresetAction(
                customPreset, settings, installedPackagesSet, controller.presetApplyMode,
                context.packageName, persistPerApp, notifyPerApp
            )
        },
        onRequestSaveCustomPreset = { controller.showSavePresetDialog = true },
        onRequestDeleteCustomPreset = { controller.confirmDeletePreset = it },
        onRequestClearSelectedApps = { controller.confirmClearSelected = true },
        onSelectPerAppMode = { mode -> vpnViewModel.persistSettings(settings.copy(perAppMode = mode)) },
        onToggleAppPackage = { pkg, isChecked ->
            val updated = if (isChecked) (settings.selectedAppPackages + pkg).distinct() else settings.selectedAppPackages - pkg
            vpnViewModel.persistSettings(settings.copy(selectedAppPackages = updated))
        },
        selfPackageName = context.packageName
    )
}

@Composable
internal fun VpnPerAppOverlayDialogs(
    uiState: VpnUiState,
    controller: VpnPerAppController,
    vpnViewModel: VpnViewModel,
    context: Context,
    messenger: AppMessenger?
) {
    VpnPerAppOverlayDialogs(
        settings = uiState.settings,
        selfPackageName = context.packageName,
        showSavePresetDialog = controller.showSavePresetDialog,
        confirmDeletePreset = controller.confirmDeletePreset,
        confirmClearSelected = controller.confirmClearSelected,
        onDismissSavePreset = { controller.showSavePresetDialog = false },
        onDismissDeletePreset = { controller.confirmDeletePreset = null },
        onDismissClearSelected = { controller.confirmClearSelected = false },
        onResetSelectedFilter = { controller.showSelectedOnly = false },
        onPersistSettings = { updated, markDirty -> vpnViewModel.persistSettings(updated, markDirtyIfConnected = markDirty) },
        onNotify = { msg, lvl -> messenger.notify(context, msg, lvl) }
    )
}

@OptIn(ExperimentalLayoutApi::class)
fun LazyListScope.vpnPerAppSectionItems(
    settings: VpnSettings,
    installedApps: List<InstalledAppItem>,
    filteredApps: List<InstalledAppItem>,
    selectedPackagesSet: Set<String>,
    installedPackagesSet: Set<String>,
    isLoadingApps: Boolean,
    appSearchQuery: String,
    onAppSearchQueryChange: (String) -> Unit,
    showSystemApps: Boolean,
    onToggleShowSystemApps: () -> Unit,
    showSelectedOnly: Boolean,
    onToggleShowSelectedOnly: () -> Unit,
    presetApplyMode: PerAppPresetApplyMode,
    onSelectPresetApplyMode: (PerAppPresetApplyMode) -> Unit,
    onApplyPreset: (PerAppPreset) -> Unit,
    onAddMissingAiApps: (List<String>) -> Unit,
    onApplyCustomPreset: (CustomPerAppPreset) -> Unit,
    onRequestSaveCustomPreset: () -> Unit,
    onRequestDeleteCustomPreset: (CustomPerAppPreset) -> Unit,
    onRequestClearSelectedApps: () -> Unit,
    onSelectPerAppMode: (PerAppProxyMode) -> Unit,
    onToggleAppPackage: (packageName: String, checked: Boolean) -> Unit,
    selfPackageName: String = PerAppPresets.DEFAULT_SELF_PACKAGE
) {
    item(key = "vpn_apps_header") {
        val labelByPackage = installedApps.associate { it.packageName to it.label }
        val installedKnown = installedPackagesSet.isNotEmpty()
        val missingAiPackages = PerAppPresets.findUnselectedAiApps(
            currentMode = settings.perAppMode,
            currentSelected = selectedPackagesSet,
            installedPackages = installedPackagesSet,
            selfPackageName = selfPackageName
        )

        AppCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.Apps,
                        contentDescription = null,
                        tint = AppColors.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text("Per-App Proxy", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                }
                Text(
                    text = when (settings.perAppMode) {
                        PerAppProxyMode.ALL_APPS -> "All"
                        PerAppProxyMode.BYPASS_SELECTED -> "Bypass ${settings.selectedAppPackages.size}"
                        PerAppProxyMode.ONLY_SELECTED -> "Only ${settings.selectedAppPackages.size}"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = AppColors.textSecondary
                )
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

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = AppColors.outline.copy(alpha = 0.5f))
            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Quick Presets", style = MaterialTheme.typography.labelLarge, color = AppColors.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = presetApplyMode == PerAppPresetApplyMode.REPLACE,
                        onClick = { onSelectPresetApplyMode(PerAppPresetApplyMode.REPLACE) },
                        label = { Text("Replace", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = presetApplyMode == PerAppPresetApplyMode.MERGE,
                        onClick = { onSelectPresetApplyMode(PerAppPresetApplyMode.MERGE) },
                        label = { Text("+ Add", fontSize = 12.sp) }
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PerAppPresets.ALL_BUILT_IN.forEach { preset ->
                    val resolved = PerAppPresets.resolve(preset, installedPackagesSet, selfPackageName)
                    val matchedCount = resolved.totalCount
                    val selectedInPreset = if (settings.perAppMode == preset.targetMode) {
                        resolved.packages.count { it in selectedPackagesSet }
                    } else {
                        0
                    }
                    val isFullyActive = settings.perAppMode == preset.targetMode &&
                        matchedCount > 0 &&
                        selectedInPreset == matchedCount
                    val isPartiallyActive = settings.perAppMode == preset.targetMode &&
                        selectedInPreset in 1 until matchedCount
                    val chipText = when {
                        !installedKnown -> "${preset.shortLabel} ($matchedCount)"
                        isPartiallyActive -> "${preset.shortLabel} ($selectedInPreset/$matchedCount)"
                        else -> "${preset.shortLabel} ($matchedCount)"
                    }
                    FilterChip(
                        selected = isFullyActive,
                        onClick = { onApplyPreset(preset) },
                        enabled = !installedKnown || matchedCount > 0,
                        leadingIcon = if (isFullyActive) {
                            {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = AppColors.success,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        } else {
                            null
                        },
                        label = {
                            Text(
                                text = chipText,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            if (missingAiPackages.isNotEmpty()) {
                val labels = missingAiPackages.map { pkg -> labelByPackage[pkg] ?: pkg }
                val preview = if (labels.size <= 2) {
                    labels.joinToString(", ")
                } else {
                    "${labels.take(2).joinToString(", ")} +${labels.size - 2} more"
                }
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AppColors.primary.copy(alpha = 0.10f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = AppColors.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "New AI app(s): $preview",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(
                            onClick = { onAddMissingAiApps(missingAiPackages) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("+ Add", fontSize = 12.sp)
                        }
                    }
                }
            }

            if (settings.customPerAppPresets.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Saved Presets (${settings.customPerAppPresets.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = AppColors.textPrimary
                )
                Spacer(Modifier.height(4.dp))
                settings.customPerAppPresets.forEach { customPreset ->
                    val matched = resolveInstalledPresetPackages(customPreset.packages, installedPackagesSet)
                    val matchedCount = matched.size
                    val modeTag = if (customPreset.mode == PerAppProxyMode.BYPASS_SELECTED) "Bypass" else "Only"
                    val isFullyActive = settings.perAppMode == customPreset.mode &&
                        matchedCount > 0 &&
                        matched.all { it in selectedPackagesSet }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = isFullyActive,
                            onClick = { onApplyCustomPreset(customPreset) },
                            enabled = !installedKnown || matchedCount > 0,
                            leadingIcon = if (isFullyActive) {
                                {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = AppColors.success,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            } else {
                                null
                            },
                            label = {
                                Text(
                                    text = "${customPreset.name} · $modeTag ($matchedCount)",
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { onRequestDeleteCustomPreset(customPreset) }) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Delete preset ${customPreset.name}",
                                tint = AppColors.danger,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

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
                        leadingIcon = {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = if (appSearchQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { onAppSearchQueryChange("") }) {
                                    Icon(
                                        Icons.Default.Clear,
                                        contentDescription = "Clear search",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        label = { Text("Search apps (${selectedPackagesSet.size} selected)", fontSize = 12.sp) }
                    )
                    TextButton(onClick = onToggleShowSystemApps) {
                        Text(if (showSystemApps) "User only" else "+ System", fontSize = 12.sp)
                    }
                }

                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = showSelectedOnly,
                        onClick = onToggleShowSelectedOnly,
                        label = {
                            Text(
                                "Selected (${selectedPackagesSet.size})",
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = onRequestSaveCustomPreset,
                        enabled = selectedPackagesSet.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Save preset", fontSize = 12.sp)
                    }
                    TextButton(
                        onClick = onRequestClearSelectedApps,
                        enabled = selectedPackagesSet.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "Clear",
                            fontSize = 12.sp,
                            color = if (selectedPackagesSet.isNotEmpty()) AppColors.danger else AppColors.textMuted
                        )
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
                val categoryTag = PerAppPresets.categoryTagFor(app.packageName)
                val suffix = listOfNotNull(
                    categoryTag,
                    if (app.isSystem) "System" else null
                ).joinToString(" · ")
                val subtitle = if (suffix.isEmpty()) app.packageName else "${app.packageName} · $suffix"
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
                        Text(
                            app.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AppColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            subtitle,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = AppColors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun VpnPerAppOverlayDialogs(
    settings: VpnSettings,
    selfPackageName: String,
    showSavePresetDialog: Boolean,
    confirmDeletePreset: CustomPerAppPreset?,
    confirmClearSelected: Boolean,
    onDismissSavePreset: () -> Unit,
    onDismissDeletePreset: () -> Unit,
    onDismissClearSelected: () -> Unit,
    onResetSelectedFilter: () -> Unit,
    onPersistSettings: (VpnSettings, Boolean) -> Unit,
    onNotify: (String, FeedbackLevel) -> Unit
) {
    val currentMode = settings.perAppMode
    val selectedCount = settings.selectedAppPackages.size
    if (showSavePresetDialog) {
        var presetNameInput by remember(showSavePresetDialog) { mutableStateOf("") }
        val trimmed = presetNameInput.trim()
        AlertDialog(
            onDismissRequest = onDismissSavePreset,
            title = { Text("Save Per-App Preset") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Saves $selectedCount selected app(s) under ${currentMode.label} mode.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                    OutlinedTextField(
                        value = presetNameInput,
                        onValueChange = { presetNameInput = it },
                        singleLine = true,
                        label = { Text("Preset name") },
                        placeholder = { Text("e.g. Work & AI") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (trimmed.isNotEmpty()) {
                            saveCustomPerAppPresetAction(
                                settings = settings,
                                presetName = trimmed,
                                selfPackageName = selfPackageName,
                                onPersistSettings = onPersistSettings,
                                onNotify = onNotify
                            )
                            onDismissSavePreset()
                        }
                    },
                    enabled = trimmed.isNotEmpty()
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissSavePreset) { Text("Cancel") }
            }
        )
    }

    confirmDeletePreset?.let { preset ->
        ConfirmActionDialog(
            title = "Delete preset?",
            message = "Remove saved preset \"${preset.name}\" (${preset.packages.size} apps)?",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                onPersistSettings(
                    settings.copy(customPerAppPresets = settings.customPerAppPresets.filterNot { it.id == preset.id }),
                    false
                )
                onNotify("Deleted preset \"${preset.name}\"", FeedbackLevel.INFO)
            },
            onDismiss = onDismissDeletePreset
        )
    }

    if (confirmClearSelected) {
        ConfirmActionDialog(
            title = "Clear selected apps?",
            message = "Remove all $selectedCount selected app(s) from ${currentMode.label}?",
            confirmLabel = "Clear",
            destructive = true,
            onConfirm = {
                onPersistSettings(settings.copy(selectedAppPackages = emptyList()), true)
                onResetSelectedFilter()
                onNotify("Cleared selected apps", FeedbackLevel.INFO)
            },
            onDismiss = onDismissClearSelected
        )
    }
}

internal fun applyBuiltInPerAppPresetAction(
    preset: PerAppPreset,
    settings: VpnSettings,
    installedPackagesSet: Set<String>,
    applyMode: PerAppPresetApplyMode,
    selfPackageName: String,
    onPersistSettings: (VpnSettings, Boolean) -> Unit,
    onNotify: (String, FeedbackLevel) -> Unit
) {
    val result = PerAppPresets.applyPreset(
        preset = preset,
        currentMode = settings.perAppMode,
        currentSelected = settings.selectedAppPackages,
        installedPackages = installedPackagesSet,
        applyMode = applyMode,
        selfPackageName = selfPackageName
    )
    if (result.matchedCount > 0 && (result.mode != settings.perAppMode || result.packages != settings.selectedAppPackages)) {
        onPersistSettings(settings.copy(perAppMode = result.mode, selectedAppPackages = result.packages), true)
    }
    val (msg, ok) = formatBuiltInPresetFeedback(preset, result, applyMode, installedPackagesSet.isNotEmpty())
    onNotify(msg, if (ok) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
}

internal fun applyCustomPerAppPresetAction(
    preset: CustomPerAppPreset,
    settings: VpnSettings,
    installedPackagesSet: Set<String>,
    applyMode: PerAppPresetApplyMode,
    selfPackageName: String,
    onPersistSettings: (VpnSettings, Boolean) -> Unit,
    onNotify: (String, FeedbackLevel) -> Unit
) {
    val result = PerAppPresets.applyCustomPackages(
        targetMode = preset.mode,
        presetPackages = preset.packages,
        currentMode = settings.perAppMode,
        currentSelected = settings.selectedAppPackages,
        installedPackages = installedPackagesSet,
        applyMode = applyMode,
        selfPackageName = selfPackageName
    )
    if (result.matchedCount > 0 && (result.mode != settings.perAppMode || result.packages != settings.selectedAppPackages)) {
        onPersistSettings(settings.copy(perAppMode = result.mode, selectedAppPackages = result.packages), true)
    }
    val (msg, ok) = formatCustomPresetFeedback(preset, result, applyMode)
    onNotify(msg, if (ok) FeedbackLevel.SUCCESS else FeedbackLevel.WARNING)
}

internal fun addMissingAiAppsAction(
    missing: List<String>,
    settings: VpnSettings,
    selfPackageName: String,
    onPersistSettings: (VpnSettings, Boolean) -> Unit,
    onNotify: (String, FeedbackLevel) -> Unit
) {
    val updated = (settings.selectedAppPackages + missing)
        .filter { it.isNotBlank() && it != selfPackageName }
        .distinct()
    val added = updated.size - settings.selectedAppPackages.size
    if (updated != settings.selectedAppPackages) {
        onPersistSettings(settings.copy(selectedAppPackages = updated), true)
    }
    if (added > 0) {
        onNotify("Added $added AI app(s) to Only Selected", FeedbackLevel.SUCCESS)
    }
}

private fun saveCustomPerAppPresetAction(
    settings: VpnSettings,
    presetName: String,
    selfPackageName: String,
    onPersistSettings: (VpnSettings, Boolean) -> Unit,
    onNotify: (String, FeedbackLevel) -> Unit
) {
    val safeMode = if (settings.perAppMode == PerAppProxyMode.BYPASS_SELECTED) {
        PerAppProxyMode.BYPASS_SELECTED
    } else {
        PerAppProxyMode.ONLY_SELECTED
    }
    val cleanPackages = settings.selectedAppPackages
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != selfPackageName }
        .distinct()
        .toList()
    if (cleanPackages.isEmpty()) return
    val created = CustomPerAppPreset(
        id = "custom_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}",
        name = presetName,
        mode = safeMode,
        packages = cleanPackages
    )
    onPersistSettings(settings.copy(customPerAppPresets = settings.customPerAppPresets + created), false)
    onNotify("Saved preset \"${created.name}\" (${cleanPackages.size} apps)", FeedbackLevel.SUCCESS)
}

internal fun formatBuiltInPresetFeedback(
    preset: PerAppPreset,
    result: PerAppPresetApplyResult,
    applyMode: PerAppPresetApplyMode,
    installedKnown: Boolean
): Pair<String, Boolean> {
    if (result.matchedCount == 0) {
        return "No installed ${preset.shortLabel} apps found — select apps manually" to false
    }
    if (applyMode == PerAppPresetApplyMode.MERGE && result.addedCount == 0) {
        return "All ${result.matchedCount} installed ${preset.shortLabel} apps are already selected" to true
    }
    if (applyMode == PerAppPresetApplyMode.MERGE) {
        val autoNote = if (result.autoDetectedCount > 0) " (${result.autoDetectedCount} auto-detected)" else ""
        return "Added ${result.addedCount} ${preset.shortLabel} app(s)$autoNote" to true
    }
    val scopeNote = if (installedKnown) "installed" else "apps"
    val autoNote = if (result.autoDetectedCount > 0) " · ${result.autoDetectedCount} auto-detected" else ""
    return "Applied ${preset.shortLabel} (${result.matchedCount} $scopeNote$autoNote)" to true
}

internal fun formatCustomPresetFeedback(
    preset: CustomPerAppPreset,
    result: PerAppPresetApplyResult,
    applyMode: PerAppPresetApplyMode
): Pair<String, Boolean> {
    if (result.matchedCount == 0) {
        return "None of ${preset.name}'s ${preset.packages.size} apps are installed" to false
    }
    if (applyMode == PerAppPresetApplyMode.MERGE && result.addedCount == 0) {
        return "All ${result.matchedCount} installed apps from ${preset.name} are already selected" to true
    }
    if (applyMode == PerAppPresetApplyMode.MERGE) {
        return "Added ${result.addedCount} app(s) from ${preset.name}" to true
    }
    return "Applied preset ${preset.name} (${result.matchedCount} apps)" to true
}
