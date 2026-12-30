package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshSnippet
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles

/** The nodes a command runs on. Empty when it should run on every node that is online and none is. */
internal fun snippetTargets(broadcastAll: Boolean, selectedNode: FleetNode, allNodes: List<FleetNode>): List<FleetNode> =
    if (broadcastAll) allNodes.filter { it.isOnline } else listOf(selectedNode)

/** Commands that run on the chosen node or on every node that is online. */
@Composable
fun FleetSnippetsCard(
    selectedNode: FleetNode,
    allNodes: List<FleetNode>,
    isBusy: Boolean,
    onRunSnippet: (targets: List<FleetNode>, snippet: SshSnippet) -> Unit
) {
    val context = LocalContext.current
    var snippets by remember(context) { mutableStateOf(SshSnippetStore.loadAll(context)) }
    var broadcastAll by remember { mutableStateOf(false) }
    var pendingDestructive by remember { mutableStateOf<SshSnippet?>(null) }
    var pendingDelete by remember { mutableStateOf<SshSnippet?>(null) }
    var isAdding by rememberSaveable { mutableStateOf(false) }

    val targetNodes = remember(broadcastAll, selectedNode, allNodes) { snippetTargets(broadcastAll, selectedNode, allNodes) }

    val onlineCount = allNodes.count { it.isOnline }
    SettingsGroup(title = "Commands for one or all nodes") {
        SegmentedChoice(
            options = listOf(false, true),
            selected = broadcastAll,
            onSelect = { broadcastAll = it },
            label = { all -> if (all) "All online ($onlineCount)" else "Only ${selectedNode.hostname}" },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        )
        if (targetNodes.isEmpty()) {
            Text(
                text = "No node is online, so there is nothing to run a command on.",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.textSecondary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        snippets.forEach { snippet ->
            NavRow(
                title = snippet.name,
                hint = snippet.description.ifBlank { snippet.command },
                icon = if (snippet.isDestructive) Icons.Default.Warning else Icons.Default.Terminal,
                iconTint = if (snippet.isDestructive) AppColors.warning else AppColors.primary,
                showChevron = false,
                enabled = !isBusy && targetNodes.isNotEmpty(),
                titleColor = if (targetNodes.isEmpty()) AppColors.textMuted else AppColors.textPrimary,
                onClick = { if (snippet.isDestructive) pendingDestructive = snippet else onRunSnippet(targetNodes, snippet) },
                trailing = {
                    if (!snippet.isBuiltIn) {
                        IconButton(onClick = { pendingDelete = snippet }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete the command ${snippet.name}", tint = AppColors.textSecondary)
                        }
                    }
                }
            )
        }
        NavRow(
            title = "Add command",
            hint = "Save your own command in this list",
            icon = Icons.Default.Add,
            showChevron = false,
            onClick = { isAdding = true }
        )
    }

    pendingDestructive?.let { snippet ->
        ConfirmActionDialog(
            title = "Run ${snippet.name}?",
            message = "This can delete data, stop services or restart: ${targetNodes.joinToString(", ") { it.hostname }}.\n\n${snippet.command}",
            confirmLabel = "Run",
            // The last node may have gone offline while this was open
            onConfirm = { if (targetNodes.isNotEmpty()) onRunSnippet(targetNodes, snippet) },
            onDismiss = { pendingDestructive = null }
        )
    }

    pendingDelete?.let { snippet ->
        ConfirmActionDialog(
            title = "Delete ${snippet.name}?",
            message = "Removes this command from the list on this phone. Nothing changes on the servers.\n\n${snippet.command}",
            confirmLabel = "Delete",
            icon = Icons.Default.Delete,
            onConfirm = {
                SshSnippetStore.deleteCustom(context, snippet.id)
                snippets = SshSnippetStore.loadAll(context)
            },
            onDismiss = { pendingDelete = null }
        )
    }

    if (isAdding) {
        AddCommandDialog(
            onAdd = { name, command ->
                SshSnippetStore.addCustom(context, name, command)
                snippets = SshSnippetStore.loadAll(context)
            },
            onDismiss = { isAdding = false }
        )
    }
}

@Composable
private fun AddCommandDialog(onAdd: (name: String, command: String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var command by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(imageVector = Icons.Default.Terminal, contentDescription = null, tint = AppColors.primary) },
        title = { Text("Add command") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Name") }
                )
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 6,
                    textStyle = AppTextStyles.mono,
                    label = { Text("Command") },
                    // Autocorrect would change options and paths
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
                )
                if (SshSnippetStore.looksDestructive(command)) {
                    Text(
                        text = "This can delete data, stop services or restart, so the app asks each time before it runs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onAdd(name, command)
                    onDismiss()
                },
                enabled = name.isNotBlank() && command.isNotBlank()
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
