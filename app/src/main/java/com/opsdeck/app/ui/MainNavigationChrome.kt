package com.opsdeck.app.ui

import com.opsdeck.app.ui.components.CappedFontScale
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.opsdeck.app.ui.theme.AppColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopBar(
    title: String,
    version: String? = null,
    subtitle: String,
    isRefreshing: Boolean,
    alertCount: Int,
    /** Actions that are null have no button. */
    onRefresh: (() -> Unit)?,
    onOpenAlerts: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    refreshLabel: String = "Refresh all nodes"
) {
    TopAppBar(
        title = {
            Column(modifier = Modifier.clearAndSetSemantics {
                text = AnnotatedString(if (version != null) "$title $version\n$subtitle" else "$title\n$subtitle")
            }) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(text = title, style = MaterialTheme.typography.titleLarge)
                    if (version != null) {
                        Text(
                            text = version,
                            style = MaterialTheme.typography.labelSmall,
                            color = AppColors.textSecondary,
                            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
                        )
                    }
                }
                Text(text = subtitle, style = MaterialTheme.typography.labelMedium, color = AppColors.textSecondary)
            }
        },
        actions = {
            if (onRefresh != null) IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                if (isRefreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = refreshLabel)
                }
            }
            if (onOpenAlerts != null) IconButton(onClick = onOpenAlerts) {
                BadgedBox(badge = { if (alertCount > 0) Badge { Text(alertCount.toString()) } }) {
                    Icon(
                        imageVector = Icons.Outlined.Notifications,
                        contentDescription = if (alertCount == 0) "Alerts, none active" else "Alerts, $alertCount active"
                    )
                }
            }
            if (onOpenSettings != null) IconButton(onClick = onOpenSettings) {
                Icon(imageVector = Icons.Outlined.Settings, contentDescription = "Settings")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = AppColors.background)
    )
}

/** Wide windows get the rail: landscape phones, foldables and tablets (Material 3 medium width and up). */
@Composable
@ReadOnlyComposable
fun useNavigationRail(): Boolean {
    val widthPx = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { widthPx.toDp() >= 600.dp }
}

/** Stateless bottom navigation; a dot on Dashboard flags critical alerts from any tab. */
@Composable
fun AppBottomBar(
    currentTab: NavTab,
    hasCriticalAlerts: Boolean,
    tabs: List<NavTab> = NavTab.WITH_SERVER_TOOLS,
    onTabSelected: (NavTab) -> Unit
) {
    NavigationBar(containerColor = AppColors.surface) {
        tabs.forEach { tab ->
            val selected = currentTab == tab
            NavigationBarItem(
                selected = selected,
                onClick = { onTabSelected(tab) },
                icon = { NavTabIcon(tab = tab, selected = selected, hasCriticalAlerts = hasCriticalAlerts) },
                label = { NavTabLabel(tab) },
                modifier = Modifier
                    .criticalAlertState(tab, hasCriticalAlerts)
                    .testTag("tab_${tab.name}")
            )
        }
    }
}

/** Same tabs as [AppBottomBar] as a side rail, centred vertically so they sit under the thumb in landscape. */
@Composable
fun AppNavigationRail(
    currentTab: NavTab,
    hasCriticalAlerts: Boolean,
    tabs: List<NavTab> = NavTab.WITH_SERVER_TOOLS,
    onTabSelected: (NavTab) -> Unit
) {
    NavigationRail(containerColor = AppColors.surface, windowInsets = WindowInsets(0, 0, 0, 0)) {
        Spacer(Modifier.weight(1f))
        tabs.forEach { tab ->
            val selected = currentTab == tab
            NavigationRailItem(
                selected = selected,
                onClick = { onTabSelected(tab) },
                icon = { NavTabIcon(tab = tab, selected = selected, hasCriticalAlerts = hasCriticalAlerts) },
                label = { NavTabLabel(tab) },
                modifier = Modifier
                    .criticalAlertState(tab, hasCriticalAlerts)
                    .testTag("tab_${tab.name}")
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun NavTabLabel(tab: NavTab) = CappedFontScale {
    Text(if (tab == NavTab.DASHBOARD) "Home" else tab.title, maxLines = 1, softWrap = false)
}

@Composable
private fun NavTabIcon(tab: NavTab, selected: Boolean, hasCriticalAlerts: Boolean) {
    val icon = if (selected) tab.selectedIcon else tab.icon
    if (tab == NavTab.DASHBOARD && hasCriticalAlerts) {
        BadgedBox(badge = { Badge() }) { Icon(imageVector = icon, contentDescription = null) }
    } else {
        Icon(imageVector = icon, contentDescription = null)
    }
}

/** The red dot is visual only; TalkBack hears "Critical alerts" on the Dashboard tab instead. */
private fun Modifier.criticalAlertState(tab: NavTab, hasCriticalAlerts: Boolean): Modifier =
    if (tab == NavTab.DASHBOARD && hasCriticalAlerts) semantics { stateDescription = "Critical alerts" } else this
