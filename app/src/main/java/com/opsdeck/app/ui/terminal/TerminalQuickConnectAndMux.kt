package com.opsdeck.app.ui.terminal

import com.opsdeck.app.model.SshCommands
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.SshQuickConnectParser
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.DarkAppPalette

internal data class MuxShortcut(
    val label: String,
    val rawSequence: String? = null,
    val shellCommand: String? = null
)

internal val DEFAULT_MUX_SHORTCUTS = listOf(
    MuxShortcut("tmux attach", shellCommand = com.opsdeck.app.domain.HostStartupCommandPolicy.DEFAULT_TMUX_ATTACH_COMMAND),
    MuxShortcut("^B", rawSequence = "\u0002"),
    MuxShortcut("New Win", rawSequence = "\u0002c"),
    MuxShortcut("Next", rawSequence = "\u0002n"),
    MuxShortcut("Split |", rawSequence = "\u0002%"),
    MuxShortcut("Split —", rawSequence = "\u0002\""),
    MuxShortcut("Next pane", rawSequence = "\u0002o"),
    MuxShortcut("Detach", rawSequence = "\u0002d"),
    MuxShortcut("tmux ls", shellCommand = "tmux ls")
)

@Composable
internal fun TerminalTabStrip(
    tabs: List<PersistentTerminalSession>,
    activeTabId: String,
    onSelectTab: (String) -> Unit,
    onAddTab: () -> Unit,
    onCloseTab: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        itemsIndexed(tabs, key = { _, tab -> tab.sessionId }) { index, tab ->
            val selected = tab.sessionId == activeTabId
            val hostLabel = tab.connectedHostname ?: "Shell ${index + 1}"
            val level = when {
                tab.isConnected -> StatusLevel.OK
                tab.isConnecting || tab.isReconnecting -> StatusLevel.WARNING
                else -> StatusLevel.UNKNOWN
            }
            InputChip(
                selected = selected,
                onClick = { onSelectTab(tab.sessionId) },
                leadingIcon = {
                    StatusDot(level = level, pulse = tab.isConnecting || tab.isReconnecting)
                },
                label = {
                    // Ellipsis instead of a hard 14-char cut, so hosts sharing a prefix are still told apart
                    Text(
                        text = "${index + 1}·$hostLabel",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                        modifier = Modifier.widthIn(max = 140.dp)
                    )
                },
                trailingIcon = if (tabs.size > 1) {
                    {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close tab ${index + 1}",
                            modifier = Modifier
                                .size(18.dp)
                                .clickable(role = Role.Button, onClickLabel = "Close tab ${index + 1}") { onCloseTab(tab.sessionId) }
                        )
                    }
                } else null,
                colors = InputChipDefaults.inputChipColors(
                    selectedContainerColor = AppColors.primary.copy(alpha = 0.2f),
                    selectedLabelColor = AppColors.primary
                )
            )
        }
        if (tabs.size < SshCommands.MAX_TERMINAL_TABS) {
            item(key = "add_tab") {
                SuggestionChip(
                    onClick = onAddTab,
                    icon = {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "New terminal tab",
                            modifier = Modifier.size(15.dp)
                        )
                    },
                    label = { Text("Tab", fontSize = 12.sp) }
                )
            }
        }
    }
}

@Composable
internal fun TerminalMuxBar(
    onShortcutClick: (MuxShortcut) -> Unit,
    modifier: Modifier = Modifier,
    shortcuts: List<MuxShortcut> = DEFAULT_MUX_SHORTCUTS
) {
    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(shortcuts, key = { it.label }) { shortcut ->
            val isPrefix = shortcut.label == "^B" || shortcut.label == "tmux attach"
            SuggestionChip(
                onClick = { onShortcutClick(shortcut) },
                label = {
                    Text(
                        text = shortcut.label,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = if (isPrefix) FontWeight.Bold else FontWeight.Medium
                    )
                },
                colors = SuggestionChipDefaults.suggestionChipColors(
                    // The mux bar sits on the always-dark terminal card, so its chips use the terminal surface in both themes
                    containerColor = if (isPrefix) AppColors.primary.copy(alpha = 0.16f) else AppColors.terminalSurface,
                    labelColor = if (isPrefix) AppColors.primary else DarkAppPalette.textPrimary
                )
            )
        }
    }
}

@Composable
internal fun FreeSshQuickConnectDialog(
    recentNodes: List<FleetNode>,
    onDismiss: () -> Unit,
    onConnect: (SshQuickConnectTarget, String?, Boolean) -> Unit,
    onRemoveRecent: (FleetNode) -> Unit = {},
    onClearRecent: () -> Unit = {}
) {
    var rawInput by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var pinBookmark by rememberSaveable { mutableStateOf(true) }
    var confirmClearRecent by remember { mutableStateOf(false) }
    if (confirmClearRecent) {
        ConfirmActionDialog(
            title = "Clear all saved hosts?",
            message = "Removes ${recentNodes.size} saved and recent ad-hoc hosts, including pinned bookmarks.",
            confirmLabel = "Clear all",
            onConfirm = onClearRecent,
            onDismiss = { confirmClearRecent = false }
        )
    }
    val parsedTarget = remember(rawInput) { SshQuickConnectParser.parse(rawInput) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Free SSH Quick Connect") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Connect to any server without adding it to your fleet. Paste a command like ssh root@203.0.113.4 -p 2222 or user@host:port.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
                OutlinedTextField(
                    value = rawInput,
                    onValueChange = { rawInput = it },
                    label = { Text("SSH target") },
                    placeholder = { Text("ssh root@203.0.113.4 -p 2222") },
                    singleLine = true,
                    keyboardOptions = TerminalKeyboardOptions,
                    modifier = Modifier.fillMaxWidth()
                )
                if (parsedTarget != null) {
                    Text(
                        text = "Target: ${parsedTarget.displayLabel} (port ${parsedTarget.port})",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = AppColors.primary
                    )
                } else if (rawInput.isNotBlank()) {
                    Text(
                        text = "Enter host, user@host:port, or ssh user@ip -p port",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppColors.warning
                    )
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password (optional)") },
                    placeholder = { Text("Leave blank to use saved SSH key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = pinBookmark, role = Role.Checkbox, onValueChange = { pinBookmark = it }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = pinBookmark, onCheckedChange = null)
                    Text(
                        text = "Pin bookmark across restarts (host/user/port only)",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                }
                if (recentNodes.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Saved / recent ad-hoc hosts",
                            style = MaterialTheme.typography.labelMedium,
                            color = AppColors.textSecondary
                        )
                        if (recentNodes.size > 1) {
                            TextButton(onClick = { confirmClearRecent = true }) {
                                Text("Clear all", fontSize = 12.sp, color = AppColors.danger)
                            }
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(recentNodes, key = { "${it.sshUser}@${it.hostname}:${it.sshPort}" }) { node ->
                            InputChip(
                                selected = false,
                                onClick = {
                                    rawInput = if (node.sshPort == 22) {
                                        "ssh ${node.sshUser}@${node.publicIp}"
                                    } else {
                                        "ssh ${node.sshUser}@${node.publicIp} -p ${node.sshPort}"
                                    }
                                },
                                label = {
                                    Text(
                                        "${node.sshUser}@${node.hostname}",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp
                                    )
                                },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove ${node.hostname}",
                                        tint = AppColors.danger,
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clickable(role = Role.Button, onClickLabel = "Remove ${node.hostname}") { onRemoveRecent(node) }
                                    )
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    parsedTarget?.let { onConnect(it, password.takeIf { p -> p.isNotEmpty() }, pinBookmark) }
                },
                enabled = parsedTarget != null
            ) {
                Text("Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
