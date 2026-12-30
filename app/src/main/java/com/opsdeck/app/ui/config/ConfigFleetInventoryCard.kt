package com.opsdeck.app.ui.config

import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.FileOpen
import com.opsdeck.app.ui.components.SettingsGroup
import com.opsdeck.app.ui.components.NavRow
import com.opsdeck.app.model.AppContainer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.opsdeck.app.model.FleetInventory
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the list of nodes as a file, for example to hand it to someone else. */
@Composable
internal fun NodeListFileGroup(onFleetChanged: () -> Unit) {
    val context = LocalContext.current
    val gateways = remember(context) { AppContainer.get(context) }
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val nodes = gateways.fleetRepository.loadSavedNodes(context)
                    writeExportDocument(context, uri) { FleetInventory.exportFleetJson(nodes) }
                    nodes.size
                }
            }
            res.onSuccess { count ->
                messenger.notify(context, "Saved $count nodes", FeedbackLevel.SUCCESS)
            }.onFailure { err ->
                messenger.notify(context, err.message ?: "Could not save the list", FeedbackLevel.ERROR)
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
                        com.opsdeck.app.config.ConfigParser.readBoundedUtf8(input)
                    } ?: throw IllegalStateException("Could not read JSON file")
                    val imported = FleetInventory.importFleetJson(raw).getOrThrow()
                    gateways.fleetRepository.importNodes(context, imported)
                    imported.size
                }
            }
            res.onSuccess { count ->
                messenger.notify(context, "Added or updated $count nodes", FeedbackLevel.SUCCESS)
                onFleetChanged()
            }.onFailure { err ->
                messenger.notify(context, err.message ?: "Could not read the list", FeedbackLevel.ERROR)
            }
        }
    }

    SettingsGroup(title = "Only the list of nodes") {
        NavRow(
            title = "Save the node list",
            icon = Icons.Default.SaveAlt,
            showChevron = false,
            onClick = { exportLauncher.launch("opsdeck_fleet_inventory.json") }
        )
        NavRow(
            title = "Add nodes from a file",
            hint = "Nodes with the same name are updated",
            icon = Icons.Default.FileOpen,
            showChevron = false,
            onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) }
        )
    }
}
