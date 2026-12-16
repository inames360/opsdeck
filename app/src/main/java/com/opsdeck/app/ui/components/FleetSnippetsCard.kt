package com.opsdeck.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshSnippet
import com.opsdeck.app.model.SshSnippetStore
import com.opsdeck.app.ui.theme.AppColors

/**
 * Reusable single-node / broadcast multi-node SSH snippet runner card for [QuickMaintenanceScreen].
 */
@OptIn(ExperimentalLayoutApi::class)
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

    AppCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Fleet Snippets",
                style = MaterialTheme.typography.titleSmall,
                color = AppColors.textPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = !broadcastAll,
                    onClick = { broadcastAll = false },
                    label = { Text(selectedNode.hostname, fontSize = 11.sp) }
                )
                FilterChip(
                    selected = broadcastAll,
                    onClick = { broadcastAll = true },
                    label = { Text("All Online (${allNodes.count { it.isOnline }})", fontSize = 11.sp) }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            snippets.forEach { snippet ->
                AssistChip(
                    onClick = {
                        if (isBusy) return@AssistChip
                        if (snippet.isDestructive) {
                            pendingDestructive = snippet
                        } else {
                            onRunSnippet(targetNodes, snippet)
                        }
                    },
                    enabled = !isBusy,
                    leadingIcon = {
                        Icon(
                            imageVector = if (snippet.isDestructive) Icons.Default.Warning else Icons.Default.Terminal,
                            contentDescription = null,
                            tint = if (snippet.isDestructive) AppColors.warning else AppColors.primary,
                            modifier = Modifier.size(15.dp)
                        )
                    },
                    label = { Text(snippet.name, fontSize = 11.sp) }
                )
            }
        }
    }

    pendingDestructive?.let { snippet ->
        AlertDialog(
            onDismissRequest = { pendingDestructive = null },
            title = { Text("Run destructive snippet?") },
            text = {
                Text(
                    "Run \"${snippet.name}\" (${snippet.command}) on ${targetNodes.joinToString(", ") { it.hostname }}?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val toRun = snippet
                    pendingDestructive = null
                    onRunSnippet(targetNodes, toRun)
                }) {
                    Text("Run", color = AppColors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDestructive = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}
