package com.opsdeck.app.ui.config

import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNodeSupport
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.FleetInventory
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Phase 3 (#25 Fleet as Data): lets the user add custom server nodes or import/export
 * their fleet inventory JSON via Android SAF without rebuilding the APK.
 */
@Composable
fun ConfigFleetInventoryCard(
    onFleetChanged: () -> Unit = {},
    reloadKey: Int = 0
) {
    val context = LocalContext.current
    val gateways = remember(context) { AppContainer.get(context) }
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current
    var showAddNodeDialog by remember { mutableStateOf(false) }
    LaunchedEffect(reloadKey) {
        if (reloadKey > 0) {
            showAddNodeDialog = false
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val nodes = gateways.fleetRepository.loadSavedNodes(context)
                    val json = FleetInventory.exportFleetJson(nodes)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("Could not open destination file")
                    nodes.size
                }
            }
            res.onSuccess { count ->
                messenger.notify(context, "Exported $count fleet nodes to JSON", FeedbackLevel.SUCCESS)
            }.onFailure { err ->
                messenger.notify(context, err.message ?: "Fleet export failed", FeedbackLevel.ERROR)
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).readText()
                    } ?: throw IllegalStateException("Could not read JSON file")
                    val imported = FleetInventory.importFleetJson(raw).getOrThrow()
                    val importedByKey = imported.associateBy { it.hostname.lowercase() }
                    val customOnly = imported.filterNot { FleetNodeSupport.isBuiltInNode(it.hostname) }
                    val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
                    val existingCustom = try {
                        FleetNodeSupport.gson.fromJson<List<FleetNode?>>(
                            prefs.customNodesJson,
                            FleetNodeSupport.FLEET_NODE_LIST_TYPE
                        ).orEmpty().mapNotNull { FleetNodeSupport.sanitizeDecodedNode(it) }
                    } catch (e: Exception) {
                        com.opsdeck.app.model.SafeLog.d("ConfigFleetInventoryCard", "L114: ${e.javaClass.simpleName}")
                        emptyList()
                    }
                    val existingCustomKeys = existingCustom.map { it.hostname.lowercase() }.toSet()
                    val mergedCustom = existingCustom.map { cur -> importedByKey[cur.hostname.lowercase()] ?: cur } +
                        customOnly.filter { it.hostname.lowercase() !in existingCustomKeys }
                    val existing = gateways.fleetRepository.loadSavedNodes(context)
                    val existingKeys = existing.map { it.hostname.lowercase() }.toSet()
                    val mergedCache = existing.map { cur -> importedByKey[cur.hostname.lowercase()] ?: cur } +
                        imported.filter { it.hostname.lowercase() !in existingKeys }
                    prefs.customNodesJson = FleetInventory.exportFleetJson(mergedCustom)
                    gateways.fleetRepository.saveNodesCache(context, mergedCache)
                    imported.size
                }
            }
            res.onSuccess { count ->
                messenger.notify(context, "Imported $count fleet nodes from JSON", FeedbackLevel.SUCCESS)
                onFleetChanged()
            }.onFailure { err ->
                messenger.notify(context, err.message ?: "Fleet import failed", FeedbackLevel.ERROR)
            }
        }
    }

    AppCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Default.Dns, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
            Column {
                Text("Fleet Inventory (Data-Driven)", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                Text("Add custom server nodes or import/export fleet JSON without rebuilding", style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary)
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(
                onClick = { showAddNodeDialog = true },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add server", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = { exportLauncher.launch("opsdeck_fleet_inventory.json") },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Export", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Import", fontSize = 11.sp)
            }
        }
    }

    if (showAddNodeDialog) {
        com.opsdeck.app.ui.screens.AddHostDialog(
            onDismiss = { showAddNodeDialog = false },
            onAddHost = { newNode ->
                if (FleetNodeSupport.isBuiltInNode(newNode.hostname)) {
                    messenger.notify(context, "${newNode.hostname} is a built-in node — use Refresh", FeedbackLevel.WARNING)
                    showAddNodeDialog = false
                    return@AddHostDialog
                }
                showAddNodeDialog = false
                scope.launch {
                    withContext(Dispatchers.IO) {
                        gateways.sshSession.disconnectNode(newNode, "host_config_updated", resetAuthLockout = true)
                        gateways.fleetRepository.saveCustomNode(context, newNode)
                        val existing = gateways.fleetRepository.loadSavedNodes(context)
                        val merged = existing.filterNot { it.hostname.equals(newNode.hostname, ignoreCase = true) } + newNode
                        gateways.fleetRepository.saveNodesCache(context, merged)
                    }
                    onFleetChanged()
                }
            }
        )
    }
}
