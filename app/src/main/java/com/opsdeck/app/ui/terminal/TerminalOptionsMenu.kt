package com.opsdeck.app.ui.terminal

import com.opsdeck.app.ui.theme.DarkAppPalette
import com.opsdeck.app.ui.components.MoreMenuItem
import com.opsdeck.app.ui.components.MoreMenu
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.Icons
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import com.opsdeck.app.ui.theme.AppColors

private val FONT_SIZES = 9..18

/** What is set once and then left alone: text size, screen size, the startup command. Stays open while the size is changed. */
@Composable
internal fun TerminalOptionsMenu(
    fontSizeSp: Int,
    onFontSizeChange: (Int) -> Unit,
    gridSizes: List<String>,
    selectedGridSize: String,
    onGridSizeChange: (String) -> Unit,
    startupCommand: String?,
    onEditStartupCommand: () -> Unit,
    onCopySshCommand: () -> Unit
) {
    MoreMenu(label = "Terminal options", tint = DarkAppPalette.textSecondary) { close ->
        Row(modifier = Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Text size", style = MaterialTheme.typography.bodyLarge, color = AppColors.textPrimary, modifier = Modifier.weight(1f))
            IconButton(onClick = { onFontSizeChange(fontSizeSp - 1) }, enabled = fontSizeSp > FONT_SIZES.first) {
                Icon(Icons.Default.Remove, contentDescription = "Smaller text")
            }
            Text("$fontSizeSp", style = MaterialTheme.typography.bodyLarge, color = AppColors.textPrimary)
            IconButton(onClick = { onFontSizeChange(fontSizeSp + 1) }, enabled = fontSizeSp < FONT_SIZES.last) {
                Icon(Icons.Default.Add, contentDescription = "Larger text")
            }
        }
        HorizontalDivider()
        gridSizes.forEach { size ->
            DropdownMenuItem(
                text = { Text("Screen $size") },
                leadingIcon = { RadioButton(selected = size == selectedGridSize, onClick = null) },
                onClick = { onGridSizeChange(size) }
            )
        }
        HorizontalDivider()
        MoreMenuItem(
            title = if (startupCommand == null) "Startup command…" else "Startup command: on",
            icon = Icons.Default.PlayArrow,
            onClick = { close(); onEditStartupCommand() }
        )
        MoreMenuItem("Copy SSH command", Icons.Default.ContentCopy, onClick = { close(); onCopySshCommand() })
    }
}
