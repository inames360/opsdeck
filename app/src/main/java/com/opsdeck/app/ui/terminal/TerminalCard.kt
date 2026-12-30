package com.opsdeck.app.ui.terminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.TERMINAL_GRID_SIZES
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.screens.ActionsViewModel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.DarkAppPalette

/** The dark card with the status line, the tmux keys and the output. */
@Composable
internal fun TerminalCard(
    page: TerminalPage,
    model: ActionsViewModel,
    isFullScreen: Boolean,
    onToggleFullScreen: () -> Unit,
    onCopyText: (String) -> Unit,
    onShortcut: (MuxShortcut) -> Unit,
    modifier: Modifier = Modifier
) {
    var showMuxBar by rememberSaveable { mutableStateOf(true) }
    var fontSizeSp by remember(model) { mutableIntStateOf(model.fontSizeSp) }
    Card(
        modifier = modifier,
        shape = if (isFullScreen) RectangleShape else RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = AppColors.terminalBackground)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (isFullScreen) 4.dp else 12.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TerminalStatus(page)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MuxChip(isOn = showMuxBar, onClick = { showMuxBar = !showMuxBar })
                        IconButton(onClick = onToggleFullScreen) {
                            Icon(
                                imageVector = if (isFullScreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                contentDescription = if (isFullScreen) "Exit full screen terminal" else "Full screen terminal",
                                tint = if (isFullScreen) DarkAppPalette.primary else DarkAppPalette.textSecondary
                            )
                        }
                        TerminalOptionsMenu(
                            fontSizeSp = fontSizeSp,
                            onFontSizeChange = { size ->
                                fontSizeSp = size
                                model.fontSizeSp = size
                            },
                            gridSizes = TERMINAL_GRID_SIZES.map { it.first },
                            selectedGridSize = page.session.selectedGridPreset,
                            onGridSizeChange = { label -> model.setGridSize(page.session, label) },
                            startupCommand = page.startupCommand,
                            onEditStartupCommand = { page.questions.isStartupCommandOpen = true },
                            onCopySshCommand = { onCopyText(page.selectedNode.formattedSshCommand) }
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showMuxBar,
                    enter = expandVertically(),
                    exit = shrinkVertically()
                ) {
                    TerminalMuxBar(isConnected = page.isConnected, onShortcutClick = onShortcut)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            TerminalOutput(session = page.session, fontSizeSp = fontSizeSp, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun RowScope.TerminalStatus(page: TerminalPage) {
    val isTrying = page.isReconnecting || page.isConnecting
    Row(
        modifier = Modifier.weight(1f),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(
            level = when {
                page.isConnected -> StatusLevel.OK
                isTrying -> StatusLevel.WARNING
                else -> StatusLevel.UNKNOWN
            },
            pulse = isTrying
        )
        Text(
            text = "${page.statusText} · ${page.selectedNode.sshUser}@${page.selectedNode.hostname}",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            color = if (page.isReconnecting) AppColors.warning else DarkAppPalette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MuxChip(isOn: Boolean, onClick: () -> Unit) {
    SuggestionChip(
        onClick = onClick,
        label = { Text("tmux", fontSize = 12.sp) },
        colors = SuggestionChipDefaults.suggestionChipColors(
            containerColor = if (isOn) DarkAppPalette.primary.copy(alpha = 0.22f) else AppColors.terminalSurface,
            labelColor = if (isOn) DarkAppPalette.primary else DarkAppPalette.textSecondary
        )
    )
}
