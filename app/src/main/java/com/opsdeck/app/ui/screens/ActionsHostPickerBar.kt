package com.opsdeck.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.theme.AppColors

/** Server picker and Connect/Disconnect bar at the top of the terminal; host-switch rules stay in [ActionsScreen]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionsHostPickerBar(
    selectedNode: FleetNode,
    nodes: List<FleetNode>,
    recentAdHocNodes: List<FleetNode>,
    isConnected: Boolean,
    isConnecting: Boolean,
    isReconnecting: Boolean,
    onOpenQuickConnect: () -> Unit,
    onRemoveAdHoc: (FleetNode) -> Unit,
    onPickAdHoc: (FleetNode) -> Unit,
    onPickNode: (FleetNode) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    var isExpanded by remember { mutableStateOf(false) }
    AppCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExposedDropdownMenuBox(
                expanded = isExpanded,
                onExpandedChange = { isExpanded = !isExpanded },
                modifier = Modifier.weight(1f)
            ) {
                OutlinedTextField(
                    value = selectedNode.hostname,
                    onValueChange = {},
                    readOnly = true,
                    label = {
                        Text(
                            when (selectedNode.provider) {
                                SshQuickConnectTarget.AD_HOC_PROVIDER -> "Other host"
                                else -> "Node"
                            }
                        )
                    },
                    singleLine = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = isExpanded) },
                    modifier = Modifier.menuAnchor(type = ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = true)
                )
                ExposedDropdownMenu(
                    expanded = isExpanded,
                    onDismissRequest = { isExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                "Connect to another host…",
                                color = AppColors.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        },
                        onClick = {
                            isExpanded = false
                            onOpenQuickConnect()
                        }
                    )
                    if (recentAdHocNodes.isNotEmpty()) {
                        HorizontalDivider()
                        recentAdHocNodes.forEach { adHoc ->
                            DropdownMenuItem(
                                text = { Text("${adHoc.sshUser}@${adHoc.hostname}") },
                                trailingIcon = {
                                    IconButton(
                                        onClick = { onRemoveAdHoc(adHoc) },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Remove ${adHoc.hostname}",
                                            tint = AppColors.danger,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                },
                                onClick = {
                                    isExpanded = false
                                    onPickAdHoc(adHoc)
                                }
                            )
                        }
                    }
                    HorizontalDivider()
                    nodes.forEach { node ->
                        DropdownMenuItem(
                            text = { Text("${node.hostname} · ${node.regionShortCode}") },
                            onClick = {
                                isExpanded = false
                                onPickNode(node)
                            }
                        )
                    }
                }
            }

            if (isConnected || isReconnecting) {
                OutlinedButton(
                    onClick = onDisconnect,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(if (isReconnecting) "Cancel" else "Disconnect", fontSize = 12.sp)
                }
            } else {
                Button(
                    onClick = onConnect,
                    enabled = !isConnecting,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppColors.primary,
                        contentColor = AppColors.onStatus
                    )
                ) {
                    Text(if (isConnecting) "Connecting…" else "Connect", fontSize = 12.sp)
                }
            }
        }
    }
}
