package com.opsdeck.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.Spacing

/** Pick a target node for a dashboard quick action; reachable nodes are listed first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodePickerSheet(
    title: String,
    nodes: List<FleetNode>,
    onPick: (FleetNode) -> Unit,
    onDismiss: () -> Unit,
    subtitle: String? = null
) {
    val ordered = remember(nodes) { nodes.sortedWith(compareBy({ !it.isOnline }, { it.hostname })) }
    AppBottomSheet(onDismiss = onDismiss) {
        Column(modifier = Modifier.padding(horizontal = Spacing.xl)) {
            Text(text = title, style = MaterialTheme.typography.titleLarge, color = AppColors.textPrimary)
            if (subtitle != null) {
                Text(text = subtitle, style = MaterialTheme.typography.bodyMedium, color = AppColors.textSecondary)
            }
        }
        LazyColumn(contentPadding = PaddingValues(top = Spacing.sm, bottom = Spacing.xl)) {
            items(ordered, key = { it.hostname }) { node ->
                val level = node.healthLevel()
                ListItem(
                    headlineContent = { Text(text = node.hostname, style = AppTextStyles.metricMedium) },
                    supportingContent = { Text("${node.regionDisplayName} · ${node.tailscaleIp}") },
                    leadingContent = { StatusDot(level = level, size = 12.dp) },
                    trailingContent = { StatusChip(text = node.healthLabel(), level = level) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClickLabel = "Select ${node.hostname}") { onPick(node) }
                        .padding(horizontal = Spacing.sm)
                )
            }
        }
    }
}
