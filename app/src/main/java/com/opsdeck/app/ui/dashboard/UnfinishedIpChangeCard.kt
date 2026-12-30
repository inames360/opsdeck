package com.opsdeck.app.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.IpChange
import com.opsdeck.app.model.PendingIpRotation
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.MigrateIpDialog
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.Spacing

/** The nodes whose cloud IP change stopped halfway, without the one that is being changed right now. */
internal fun unfinishedIpChanges(open: List<PendingIpRotation>, nodes: List<FleetNode>, running: IpChange?): List<Pair<FleetNode, PendingIpRotation>> =
    open.mapNotNull { note -> nodes.firstOrNull(note::isOf)?.let { it to note } }
        .filterNot { (node, _) -> running?.isRunning == true && running.hostname.equals(node.hostname, ignoreCase = true) }

/**
 * A cloud change gives the old IP back before it gets the new one. When Android ended the app in between, the server has
 * no public IP and only looks offline, so Home says what happened.
 */
@Composable
internal fun UnfinishedIpChangeCards(nodes: List<FleetNode>) {
    val context = LocalContext.current
    val container = remember(context) { AppContainer.get(context) }
    val open by container.pendingIpRotations.open.collectAsStateWithLifecycle()
    val running by container.ipChanges.state.collectAsStateWithLifecycle()
    var finishing by rememberSaveable { mutableStateOf<String?>(null) }
    var forgetting by remember { mutableStateOf<PendingIpRotation?>(null) }
    val unfinished = remember(open, nodes, running) { unfinishedIpChanges(open, nodes, running) }

    if (unfinished.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            unfinished.forEach { (node, note) ->
                AppCard(contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm)) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(
                            text = "The IP change of ${node.hostname} is not finished",
                            style = MaterialTheme.typography.titleSmall,
                            color = AppColors.danger
                        )
                        Text(
                            text = "Until it is, the server may have no public IP and look offline.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppColors.textSecondary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { forgetting = note }) { Text("Dismiss") }
                            Button(onClick = { finishing = node.hostname }) { Text("Finish now") }
                        }
                    }
                }
            }
        }
    }

    // The dialog stays open while the change runs, though the card is gone by then
    nodes.firstOrNull { it.hostname == finishing }?.let { node -> MigrateIpDialog(node = node, onDismiss = { finishing = null }) }
    forgetting?.let { note ->
        ConfirmActionDialog(
            title = "Dismiss this IP change?",
            message = "OpsDeck forgets which cloud server it was. If the server has no public IP, give it one on the website of your cloud provider.",
            confirmLabel = "Dismiss",
            onConfirm = { container.pendingIpRotations.forget(note.oldIp) },
            onDismiss = { forgetting = null }
        )
    }
}
