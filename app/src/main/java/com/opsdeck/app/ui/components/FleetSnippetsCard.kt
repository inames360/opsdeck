package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshSnippet
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.ui.theme.AppColors

/** Commands that run on the chosen node or on every node that is online. */
@Composable
fun FleetSnippetsCard(
    selectedNode: FleetNode,
    allNodes: List<FleetNode>,
    isBusy: Boolean,
    onRunSnippet: (targets: List<FleetNode>, snippet: SshSnippet) -> Unit
) {
    val context = LocalContext.current
    val snippets = remember(context) { SshSnippetStore.loadAll(context) }
    var broadcastAll by remember { mutableStateOf(false) }
    var pendingDestructive by remember { mutableStateOf<SshSnippet?>(null) }

    val targetNodes = remember(broadcastAll, selectedNode, allNodes) {
        if (broadcastAll) allNodes.filter { it.isOnline }.ifEmpty { listOf(selectedNode) }
        else listOf(selectedNode)
    }

    val onlineCount = allNodes.count { it.isOnline }
    SettingsGroup(title = "Commands for one or all nodes") {
        SegmentedChoice(
            options = listOf(false, true),
            selected = broadcastAll,
            onSelect = { broadcastAll = it },
            label = { all -> if (all) "All online ($onlineCount)" else "Only ${selectedNode.hostname}" },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        )
        snippets.forEach { snippet ->
            NavRow(
                title = snippet.name,
                hint = snippet.description.ifBlank { snippet.command },
                icon = if (snippet.isDestructive) Icons.Default.Warning else Icons.Default.Terminal,
                iconTint = if (snippet.isDestructive) AppColors.warning else AppColors.primary,
                showChevron = false,
                enabled = !isBusy,
                onClick = { if (snippet.isDestructive) pendingDestructive = snippet else onRunSnippet(targetNodes, snippet) }
            )
        }
    }

    pendingDestructive?.let { snippet ->
        ConfirmActionDialog(
            title = "Run ${snippet.name}?",
            message = "This can delete data, stop services or restart: ${targetNodes.joinToString(", ") { it.hostname }}.\n\n${snippet.command}",
            confirmLabel = "Run",
            onConfirm = { onRunSnippet(targetNodes, snippet) },
            onDismiss = { pendingDestructive = null }
        )
    }
}
