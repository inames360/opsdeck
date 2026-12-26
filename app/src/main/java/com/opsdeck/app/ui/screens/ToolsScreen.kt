package com.opsdeck.app.ui.screens

import com.opsdeck.app.ui.components.CappedFontScale
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.opsdeck.app.ui.theme.Spacing

enum class ToolsSegment(val label: String, val icon: ImageVector) {
    MAINTENANCE("Tasks", Icons.Default.Build),
    PERFORMANCE("Speed", Icons.Default.Speed),
    TERMINAL("Terminal", Icons.Default.Terminal)
}

/**
 * Operator utilities tab combining Maintenance, Speed & Ping benchmarks, and the interactive SSH Terminal.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsScreen(
    segment: ToolsSegment,
    onSegmentChange: (ToolsSegment) -> Unit,
    maintenanceContent: @Composable () -> Unit,
    performanceContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    terminalContent: @Composable () -> Unit = {},
    hideSegmentBar: Boolean = false
) {
    val holder = rememberSaveableStateHolder()
    Column(modifier = modifier.fillMaxSize()) {
        if (!hideSegmentBar) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.sm)
            ) {
                ToolsSegment.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = segment == option,
                        onClick = { onSegmentChange(option) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = ToolsSegment.entries.size),
                        icon = { SegmentedButtonDefaults.Icon(active = segment == option) { Icon(option.icon, contentDescription = null) } }
                    ) {
                        CappedFontScale { Text(option.label, maxLines = 1) }
                    }
                }
            }
        }
        holder.SaveableStateProvider(segment.name) {
            when (segment) {
                ToolsSegment.MAINTENANCE -> maintenanceContent()
                ToolsSegment.PERFORMANCE -> performanceContent()
                ToolsSegment.TERMINAL -> terminalContent()
            }
        }
    }
}
