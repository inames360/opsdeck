package com.opsdeck.app.ui.screens

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PersistentTerminalSession
import com.opsdeck.app.model.SshQuickConnectParser
import com.opsdeck.app.domain.HostStartupCommandPolicy
import com.opsdeck.app.model.SshAdHocBookmarkStore
import com.opsdeck.app.model.SshQuickConnectTarget
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.StatusDot
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.terminal.FreeSshQuickConnectDialog
import com.opsdeck.app.ui.terminal.MuxShortcut
import com.opsdeck.app.ui.terminal.TerminalMuxBar
import com.opsdeck.app.ui.terminal.TerminalAccessoryAndCommandBar
import com.opsdeck.app.ui.terminal.TerminalStartupCommandDialog
import com.opsdeck.app.ui.terminal.TerminalTabStrip
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.DarkAppPalette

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
                                SshQuickConnectTarget.AD_HOC_PROVIDER -> "Ad-hoc SSH"
                                else -> "Server"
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
                                "+ SSH to any host (user@ip -p port)…",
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
                                text = { Text("${adHoc.sshUser}@${adHoc.hostname} • Ad-hoc") },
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
                            text = { Text("${node.hostname} • ${node.regionShortCode}") },
                            onClick = {
                                isExpanded = false
                                onPickNode(node)
                            }
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onOpenQuickConnect,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "SSH to any server",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.size(4.dp))
                Text("SSH", fontSize = 12.sp)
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
