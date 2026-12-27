package com.opsdeck.app.ui.vpn

import com.opsdeck.app.ui.components.SectionTitle
import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import com.opsdeck.app.ui.components.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.opsdeck.app.R
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.AppMessenger
import com.opsdeck.app.ui.components.ChoiceRow
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.vpn.CustomPerAppPreset
import com.opsdeck.app.vpn.PerAppPresets
import com.opsdeck.app.vpn.PerAppProxyMode
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.VpnTunnelMode
import com.opsdeck.app.vpn.appGroups
import com.opsdeck.app.vpn.resolveInstalledPresetPackages
import com.opsdeck.app.vpn.withAppGroup
import com.opsdeck.app.vpn.withAppsSavedAs
import com.opsdeck.app.vpn.withPerAppMode
import com.opsdeck.app.vpn.withSavedAppList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the Apps page remembers while it is open. */
@Stable
internal class VpnAppsPageState {
    var query by mutableStateOf("")
    var showSystemApps by mutableStateOf(false)
    var showChosenOnly by mutableStateOf(false)
    var isSavingList by mutableStateOf(false)
    var deletingList by mutableStateOf<CustomPerAppPreset?>(null)
    var isClearing by mutableStateOf(false)

    /** Apps on top of the list. Not updated by single taps, so a row never moves away under the finger. */
    var onTop by mutableStateOf<Set<String>>(emptySet())
}

internal fun LazyListScope.vpnAppsPageItems(
    uiState: VpnUiState,
    state: VpnAppsPageState,
    isAdsOnly: Boolean,
    onChange: (VpnSettings) -> Unit,
    context: Context,
    messenger: AppMessenger?
) {
    val settings = uiState.settings
    val chosen = settings.selectedAppPackages.toSet()
    val installed = uiState.installedApps.mapTo(HashSet()) { it.packageName }

    /** For changes of many apps at once: these also bring the new choice to the top. */
    fun changeMany(updated: VpnSettings) {
        state.onTop = updated.selectedAppPackages.toSet()
        onChange(updated)
    }

    item(key = "vpn_apps_mode") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AppCard(contentPadding = PaddingValues(0.dp)) {
                Column(Modifier.selectableGroup()) {
                    PerAppProxyMode.entries.forEach { mode ->
                        ChoiceRow(
                            title = stringResource(mode.titleRes),
                            subtitle = stringResource(mode.hintRes),
                            selected = mode == settings.perAppMode,
                            onSelect = { if (mode != settings.perAppMode) changeMany(settings.withPerAppMode(mode)) }
                        )
                    }
                }
            }
            val note = when {
                isAdsOnly && settings.effectiveAdBlockOnlyAllApps -> R.string.vpn_apps_note_ads_only
                !isAdsOnly && settings.tunnelMode == VpnTunnelMode.PROXY_ONLY -> R.string.vpn_apps_note_proxy
                settings.perAppMode == PerAppProxyMode.ONLY_SELECTED && chosen.isEmpty() -> R.string.vpn_apps_note_empty
                else -> null
            }
            if (note != null) PageNote(stringResource(note))
            NewAiAppsCard(uiState, installed, context.packageName) { missing ->
                changeMany(settings.copy(selectedAppPackages = (settings.selectedAppPackages + missing).distinct()))
            }
        }
    }

    val groups = settings.perAppMode.appGroups()
    if (groups.isNotEmpty()) {
        item(key = "vpn_apps_groups") {
            AppGroups(settings, installed, isReady = !uiState.isLoadingApps, selfPackage = context.packageName, onChange = ::changeMany)
        }
    }

    if (settings.customPerAppPresets.isNotEmpty()) {
        item(key = "vpn_apps_saved") {
            SavedAppLists(
                settings = settings,
                installed = installed,
                onUse = { list, replace ->
                    val updated = settings.withSavedAppList(list, installed, context.packageName, replace)
                    if (updated == null) {
                        messenger.notify(context, context.getString(R.string.vpn_apps_list_none, list.name), FeedbackLevel.WARNING)
                    } else {
                        changeMany(updated)
                        messenger.notify(context, context.getString(R.string.vpn_apps_list_used, list.name), FeedbackLevel.SUCCESS)
                    }
                },
                onDelete = { state.deletingList = it }
            )
        }
    }

    if (settings.perAppMode == PerAppProxyMode.ALL_APPS) return
    item(key = "vpn_apps_search") { AppListHeader(state, chosen.size) }

    val shown = shownApps(uiState.installedApps, state, chosen).sortedByDescending { it.packageName in state.onTop }
    when {
        uiState.isLoadingApps -> item(key = "vpn_apps_loading") { AppsLoading() }
        shown.isEmpty() -> item(key = "vpn_apps_empty") { NoAppShown(state) }
        else -> itemsIndexed(items = shown, key = { _, app -> "app_${app.packageName}" }, contentType = { _, _ -> "app" }) { index, app ->
            AppRow(
                app = app,
                isChosen = app.packageName in chosen,
                onToggle = { on ->
                    val apps = if (on) (settings.selectedAppPackages + app.packageName).distinct() else settings.selectedAppPackages - app.packageName
                    onChange(settings.copy(selectedAppPackages = apps))
                },
                modifier = Modifier.clip(groupedRowShape(index, shown.size))
            )
        }
    }
}

/** The apps that match the search and filters. */
internal fun shownApps(apps: List<InstalledAppItem>, state: VpnAppsPageState, chosen: Set<String>): List<InstalledAppItem> {
    val query = state.query.trim()
    return apps.filter { app ->
        (!state.showChosenOnly || app.packageName in chosen) &&
            (state.showSystemApps || !app.isSystem || app.packageName in chosen) &&
            (query.isEmpty() || app.label.contains(query, ignoreCase = true) || app.packageName.contains(query, ignoreCase = true))
    }
}

@Composable
internal fun AppsLoading() {
    Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.vpn_apps_loading), style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
    }
}

@Composable
internal fun NoAppShown(state: VpnAppsPageState) {
    Text(
        text = stringResource(if (state.query.isBlank()) R.string.vpn_apps_none_chosen else R.string.vpn_apps_none_found),
        style = MaterialTheme.typography.bodySmall,
        color = AppColors.textSecondary,
        modifier = Modifier.padding(4.dp)
    )
}

/** One line below a card that says why the setting has no effect, or what is missing. */
@Composable
internal fun PageNote(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = AppColors.warning, modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
private fun NewAiAppsCard(uiState: VpnUiState, installed: Set<String>, selfPackage: String, onAdd: (List<String>) -> Unit) {
    val missing = PerAppPresets.findUnselectedAiApps(uiState.settings.perAppMode, uiState.settings.selectedAppPackages.toSet(), installed, selfPackage)
    if (missing.isEmpty()) return
    val names = missing.map { pkg -> uiState.installedApps.find { it.packageName == pkg }?.label ?: pkg }
    AppCard(contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(20.dp))
            Text(
                text = stringResource(R.string.vpn_apps_new_ai, names.joinToString(", ")),
                style = MaterialTheme.typography.bodyMedium,
                color = AppColors.textPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { onAdd(missing) }) { Text(stringResource(R.string.adb_add)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppGroups(settings: VpnSettings, installed: Set<String>, isReady: Boolean, selfPackage: String, onChange: (VpnSettings) -> Unit) {
    val groups = remember(settings.perAppMode, installed, selfPackage) {
        settings.perAppMode.appGroups().map { it to PerAppPresets.resolve(it, installed, selfPackage).packages }.filter { (_, apps) -> apps.isNotEmpty() }
    }
    Column {
        SectionTitle(stringResource(R.string.vpn_apps_groups), Modifier.padding(top = 8.dp))
        FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            groups.forEach { (group, apps) ->
                // Groups without installed apps leave once the app list is loaded
                key(group.id) {
                    val chosenCount = apps.count { it in settings.selectedAppPackages }
                    val isOn = chosenCount == apps.size
                    val count = if (chosenCount in 1 until apps.size) "$chosenCount/${apps.size}" else "${apps.size}"
                    FilterChip(
                        selected = isOn,
                        onClick = { onChange(settings.withAppGroup(group, installed, selfPackage, on = !isOn)) },
                        enabled = isReady,
                        leadingIcon = { Icon(if (isOn) Icons.Default.Check else Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        label = { Text("${appGroupTitleRes(group.id)?.let { stringResource(it) } ?: group.label} · $count") }
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedAppLists(
    settings: VpnSettings,
    installed: Set<String>,
    onUse: (CustomPerAppPreset, Boolean) -> Unit,
    onDelete: (CustomPerAppPreset) -> Unit
) {
    Column {
        SectionTitle(stringResource(R.string.vpn_apps_saved), Modifier.padding(top = 8.dp))
        AppCard(contentPadding = PaddingValues(vertical = 4.dp)) {
            settings.customPerAppPresets.forEach { list ->
                key(list.id) {
                    SavedAppListRow(
                        list = list,
                        count = resolveInstalledPresetPackages(list.packages, installed).size,
                        canMerge = list.mode == settings.perAppMode,
                        onUse = { replace -> onUse(list, replace) },
                        onDelete = { onDelete(list) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedAppListRow(list: CustomPerAppPreset, count: Int, canMerge: Boolean, onUse: (replace: Boolean) -> Unit, onDelete: () -> Unit) {
    var isMenuOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        NavRow(
            title = list.name,
            hint = stringResource(if (list.mode == PerAppProxyMode.BYPASS_SELECTED) R.string.vpn_apps_bypass else R.string.vpn_apps_only, count),
            showChevron = false,
            onClick = { onUse(true) },
            modifier = Modifier.weight(1f)
        )
        Box {
            IconButton(onClick = { isMenuOpen = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.vpn_cfg_more, list.name), tint = AppColors.textSecondary)
            }
            DropdownMenu(expanded = isMenuOpen, onDismissRequest = { isMenuOpen = false }) {
                if (canMerge) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.vpn_apps_list_merge)) },
                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, tint = AppColors.primary) },
                        onClick = {
                            isMenuOpen = false
                            onUse(false)
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.vpn_cfg_menu_remove)) },
                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = AppColors.danger) },
                    onClick = {
                        isMenuOpen = false
                        onDelete()
                    }
                )
            }
        }
    }
}

/** "12 chosen" with its two actions, then search and filters. */
@Composable
private fun AppListHeader(state: VpnAppsPageState, chosenCount: Int) {
    Column(Modifier.padding(top = 8.dp, bottom = 8.dp)) {
        SectionTitle(stringResource(R.string.vpn_apps_chosen, chosenCount)) {
            if (chosenCount > 0) {
                TextButton(onClick = { state.isSavingList = true }) { Text(stringResource(R.string.vpn_apps_save_list)) }
                TextButton(onClick = { state.isClearing = true }) { Text(stringResource(R.string.vpn_apps_clear)) }
            }
        }
        AppSearch(state)
    }
}

@Composable
internal fun AppSearch(state: VpnAppsPageState) {
    Column {
        OutlinedTextField(
            value = state.query,
            onValueChange = { state.query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
            trailingIcon = if (state.query.isEmpty()) null else {
                {
                    IconButton(onClick = { state.query = "" }) {
                        Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.vpn_apps_clear_search), modifier = Modifier.size(20.dp))
                    }
                }
            },
            placeholder = { Text(stringResource(R.string.vpn_apps_search)) }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.showChosenOnly,
                onClick = { state.showChosenOnly = !state.showChosenOnly },
                label = { Text(stringResource(R.string.vpn_apps_filter_chosen)) }
            )
            FilterChip(
                selected = state.showSystemApps,
                onClick = { state.showSystemApps = !state.showSystemApps },
                label = { Text(stringResource(R.string.vpn_apps_filter_system)) }
            )
        }
    }
}

/** The whole row toggles, and TalkBack reads the name with its state. */
@Composable
internal fun AppRow(app: InstalledAppItem, isChosen: Boolean, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(AppColors.surface)
            .heightIn(min = 58.dp)
            .toggleable(value = isChosen, role = Role.Checkbox, onValueChange = onToggle)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        AppIcon(app)
        Column(modifier = Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.titleSmall, color = AppColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = listOfNotNull(
                    PerAppPresets.categoryTagFor(app.packageName)?.let(::appTagRes)?.let { stringResource(it) },
                    if (app.isSystem) stringResource(R.string.vpn_apps_system) else null,
                    app.packageName
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Checkbox(checked = isChosen, onCheckedChange = null)
    }
}

private val iconCache = LruCache<String, ImageBitmap>(96)

/** The first letter stands in until the icon is read, and for an app without one. */
@Composable
private fun AppIcon(app: InstalledAppItem) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { 34.dp.roundToPx() }
    val icon by produceState(iconCache.get(app.packageName), app.packageName) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                // An app can be removed, or bring a broken icon
                runCatching { context.packageManager.getApplicationIcon(app.packageName).toBitmap(sizePx, sizePx).asImageBitmap() }.getOrNull()
            }?.also { iconCache.put(app.packageName, it) }
        }
    }
    Box(
        modifier = Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(if (icon == null) AppColors.surfaceVariant else AppColors.surface),
        contentAlignment = Alignment.Center
    ) {
        icon?.let { Image(bitmap = it, contentDescription = null, modifier = Modifier.size(34.dp)) }
            ?: Text(app.label.take(1).uppercase(), style = MaterialTheme.typography.labelLarge, color = AppColors.textSecondary)
    }
}

@Composable
internal fun VpnAppsPageDialogs(settings: VpnSettings, state: VpnAppsPageState, selfPackage: String, onChange: (VpnSettings, Boolean) -> Unit) {
    if (state.isSavingList) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { state.isSavingList = false },
            title = { Text(stringResource(R.string.vpn_apps_save_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.vpn_apps_save_body, settings.selectedAppPackages.size))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.vpn_apps_save_name)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        onChange(settings.withAppsSavedAs(name, selfPackage), false)
                        state.isSavingList = false
                    }
                ) { Text(stringResource(R.string.vpn_save)) }
            },
            dismissButton = { TextButton(onClick = { state.isSavingList = false }) { Text(stringResource(R.string.vpn_cancel)) } }
        )
    }
    state.deletingList?.let { list ->
        ConfirmActionDialog(
            title = stringResource(R.string.vpn_apps_delete_title, list.name),
            message = stringResource(R.string.vpn_apps_delete_body),
            confirmLabel = stringResource(R.string.vpn_cfg_menu_remove),
            onConfirm = { onChange(settings.copy(customPerAppPresets = settings.customPerAppPresets.filterNot { it.id == list.id }), false) },
            onDismiss = { state.deletingList = null }
        )
    }
    if (state.isClearing) {
        ConfirmActionDialog(
            title = stringResource(R.string.vpn_apps_clear_title),
            message = stringResource(R.string.vpn_apps_clear_body, settings.selectedAppPackages.size),
            confirmLabel = stringResource(R.string.vpn_apps_clear),
            onConfirm = {
                state.showChosenOnly = false
                state.onTop = emptySet()
                onChange(settings.copy(selectedAppPackages = emptyList()), true)
            },
            onDismiss = { state.isClearing = false }
        )
    }
}
