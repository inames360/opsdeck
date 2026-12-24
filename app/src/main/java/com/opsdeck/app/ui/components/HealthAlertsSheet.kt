package com.opsdeck.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.IncidentTriageEngine
import com.opsdeck.app.model.TriageAction
import com.opsdeck.app.model.TriageActionKind
import com.opsdeck.app.model.TriageIncident
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.AppTextStyles
import com.opsdeck.app.ui.theme.DarkAppPalette
import com.opsdeck.app.ui.theme.Spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private fun String.severityToLevel(): StatusLevel = when (uppercase()) {
    "CRITICAL" -> StatusLevel.CRITICAL
    "WARNING" -> StatusLevel.WARNING
    else -> StatusLevel.UNKNOWN
}

private fun String.severityLabel(): String = when (uppercase()) {
    "CRITICAL" -> "Critical"
    "WARNING" -> "Warning"
    else -> "Info"
}

/** Quick fixes that interrupt service get a confirmation step before running. */
private val disruptiveQuickFixes = setOf("Reboot Node", "Sync UFW")

@Composable
fun HealthAlertsSheet(
    healthScore: Int,
    alerts: List<FleetAlert>,
    onDismiss: () -> Unit,
    onDismissAlert: (String) -> Unit,
    onMuteAlert: ((String) -> Unit)? = null,
    mutedCount: Int = 0,
    onUnmuteAll: (() -> Unit)? = null,
    onClearAllAlerts: () -> Unit,
    onExecuteQuickFix: (suspend (FleetAlert) -> String)? = null,
    incidents: List<TriageIncident>? = null,
    // Long-lived scope from the caller so quick fixes survive the sheet closing
    actionScope: CoroutineScope? = null
) {
    val sheetScope = rememberCoroutineScope()
    val scope = actionScope ?: sheetScope
    var runningIncidentId by remember { mutableStateOf<String?>(null) }
    var lastActionOutput by remember { mutableStateOf<String?>(null) }
    var pendingConfirmation by remember { mutableStateOf<Pair<FleetAlert, String?>?>(null) }

    val rankedIncidents = remember(incidents, alerts) {
        when {
            incidents != null -> incidents.distinctBy { it.id }
            alerts.isNotEmpty() -> IncidentTriageEngine.rank(
                alerts = alerts,
                history = emptyMap(),
                certs = emptyList(),
                snoozedUntil = emptyMap(),
                nowMs = System.currentTimeMillis()
            )
            else -> emptyList()
        }
    }

    val critical = rankedIncidents.count { it.severity.equals("CRITICAL", ignoreCase = true) }
    val warnings = rankedIncidents.count { it.severity.equals("WARNING", ignoreCase = true) }
    val scoreLevel = when {
        healthScore >= 90 -> StatusLevel.OK
        healthScore >= 70 -> StatusLevel.WARNING
        else -> StatusLevel.CRITICAL
    }

    fun runQuickFix(alert: FleetAlert, incidentId: String = alert.id) {
        if (runningIncidentId != null) return
        val fix = onExecuteQuickFix
        if (fix == null) {
            onDismissAlert(incidentId)
            return
        }
        scope.launch {
            runningIncidentId = incidentId
            try {
                lastActionOutput = fix(alert)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastActionOutput = "${alert.quickFixAction} failed on ${alert.hostname}: ${e.localizedMessage ?: e.javaClass.simpleName}"
            } finally {
                runningIncidentId = null
            }
        }
    }

    fun dispatchTriageAction(incident: TriageIncident, action: TriageAction) {
        if (action.kind == TriageActionKind.SNOOZE) {
            onDismissAlert(incident.id)
            return
        }
        val underlyingAlert = alerts.find {
            it.hostname.equals(incident.node, ignoreCase = true) &&
                it.title.equals(incident.category, ignoreCase = true)
        }
        val categoryQuickFix = when {
            incident.category.contains("Disconnected", ignoreCase = true) || incident.category.contains("Offline", ignoreCase = true) -> "Ping Node"
            incident.category.contains("Memory", ignoreCase = true) || incident.category.contains("Swap", ignoreCase = true) -> "Clear Cache"
            incident.category.contains("CPU", ignoreCase = true) || incident.category.contains("Temperature", ignoreCase = true) || incident.category.contains("Systemd", ignoreCase = true) -> "View Processes"
            incident.category.contains("Reboot", ignoreCase = true) -> "Reboot Node"
            incident.category.contains("Brute", ignoreCase = true) -> "Sync UFW"
            else -> "Open Terminal"
        }
        val mappedQuickFix = when (action.kind) {
            TriageActionKind.SSH_TERMINAL -> underlyingAlert?.quickFixAction?.takeIf { it.isNotBlank() && it != "Check Node" } ?: categoryQuickFix
            TriageActionKind.PREVIEW_RENEW -> "Preview Renew"
            TriageActionKind.DNS_CHECK -> "Sync DNS"
            TriageActionKind.PRUNE_LOGS -> "Disk Usage"
            TriageActionKind.OPEN_NODE_DETAIL -> "Open Node"
            TriageActionKind.SNOOZE -> "Snooze 4h"
        }
        val syntheticAlert = (underlyingAlert ?: FleetAlert(
            id = incident.id,
            hostname = incident.node,
            title = incident.category,
            description = incident.why,
            severity = when (incident.severity.uppercase()) {
                "CRITICAL" -> AlertSeverity.CRITICAL
                "WARNING" -> AlertSeverity.WARNING
                else -> AlertSeverity.INFO
            },
            quickFixAction = mappedQuickFix
        )).copy(quickFixAction = mappedQuickFix)

        if (syntheticAlert.quickFixAction in disruptiveQuickFixes) {
            pendingConfirmation = syntheticAlert to incident.id
        } else {
            runQuickFix(syntheticAlert, incident.id)
        }
    }

    AppBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = "Alerts",
            subtitle = "Fleet health $healthScore% · ${rankedIncidents.size} ranked incident${if (rankedIncidents.size == 1) "" else "s"}",
            icon = Icons.Default.NotificationsActive,
            iconTint = scoreLevel.color(),
            onClose = onDismiss
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            if (rankedIncidents.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    if (critical > 0) StatusChip(text = "$critical critical", level = StatusLevel.CRITICAL)
                    if (warnings > 0) StatusChip(text = "$warnings warning${if (warnings == 1) "" else "s"}", level = StatusLevel.WARNING)
                    val info = rankedIncidents.size - critical - warnings
                    if (info > 0) StatusChip(text = "$info info", level = StatusLevel.UNKNOWN)
                }
            }

            lastActionOutput?.let { output ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(DarkAppPalette.terminalBackground, MaterialTheme.shapes.medium)
                        .padding(start = Spacing.md, top = Spacing.xs, bottom = Spacing.md)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Last action output",
                            style = MaterialTheme.typography.labelLarge,
                            color = DarkAppPalette.textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { lastActionOutput = null }) {
                            Icon(imageVector = Icons.Default.Clear, contentDescription = "Clear output", tint = DarkAppPalette.textSecondary)
                        }
                    }
                    SelectionContainer {
                        Text(
                            text = output,
                            style = AppTextStyles.mono,
                            color = DarkAppPalette.terminalText,
                            modifier = Modifier
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(end = Spacing.md)
                        )
                    }
                }
            }

            if (rankedIncidents.isEmpty()) {
                AppCard {
                    EmptyState(
                        icon = Icons.Default.CheckCircle,
                        title = "All clear",
                        message = "No active incidents across the fleet."
                    )
                }
            }
        }

        if (rankedIncidents.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                items(rankedIncidents, key = { it.id }) { incident ->
                    TriageIncidentCard(
                        incident = incident,
                        isRunning = runningIncidentId == incident.id,
                        actionsEnabled = runningIncidentId == null,
                        onSnooze4h = { onDismissAlert(incident.id) },
                        onMuteForever = onMuteAlert?.let { cb -> { cb(incident.id) } },
                        onActionClick = { action -> dispatchTriageAction(incident, action) }
                    )
                }
            }
            OutlinedButton(
                onClick = onClearAllAlerts,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg)
                    .heightIn(min = 48.dp)
            ) {
                Text("Snooze all incidents (4h)")
            }
        }
        if (mutedCount > 0 && onUnmuteAll != null) {
            Spacer(Modifier.height(Spacing.sm))
            TextButton(
                onClick = onUnmuteAll,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg)
            ) {
                Text("Unmute $mutedCount permanently muted alert(s)", color = AppColors.textSecondary)
            }
        }
        Spacer(Modifier.height(Spacing.xl))
    }

    pendingConfirmation?.let { (alert, incidentId) ->
        val isFirewall = alert.quickFixAction == "Sync UFW"
        ConfirmActionDialog(
            title = if (isFirewall) "Reload firewall on ${alert.hostname}?" else "Reboot ${alert.hostname}?",
            message = if (isFirewall) {
                "If a saved ufw rule blocks SSH, you can lose access to ${alert.hostname}."
            } else {
                "All SSH and proxy sessions on ${alert.hostname} disconnect until it comes back online."
            },
            confirmLabel = if (isFirewall) "Reload" else "Reboot",
            icon = if (isFirewall) Icons.Default.Warning else Icons.Default.RestartAlt,
            onConfirm = { runQuickFix(alert, incidentId ?: alert.id) },
            onDismiss = { pendingConfirmation = null }
        )
    }
}

@Composable
private fun TriageIncidentCard(
    incident: TriageIncident,
    isRunning: Boolean,
    actionsEnabled: Boolean,
    onSnooze4h: () -> Unit,
    onMuteForever: (() -> Unit)? = null,
    onActionClick: (TriageAction) -> Unit
) {
    val level = incident.severity.severityToLevel()
    val nonSnoozeActions = remember(incident.actions) {
        incident.actions.filter { it.kind != TriageActionKind.SNOOZE }
    }

    AppCard(contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.md, top = Spacing.md, bottom = Spacing.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            StatusDot(level = level, size = 10.dp, pulse = level == StatusLevel.CRITICAL)
            Text(
                text = "${incident.category} · ${incident.node}",
                style = MaterialTheme.typography.titleSmall,
                color = AppColors.textPrimary,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(6.dp))
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            incident.etaHuman?.let { eta ->
                StatusChip(text = "ETA $eta", level = level)
            }
            StatusChip(text = "P${incident.priority} · ${incident.severity.severityLabel()}", level = level)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = incident.why,
            style = MaterialTheme.typography.bodyMedium,
            color = AppColors.textSecondary,
            modifier = Modifier.padding(end = Spacing.xs)
        )
        Spacer(Modifier.height(8.dp))
        // Wraps onto a second line on narrow screens; a single scrolling Row clipped "Open node" off-screen
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            TagChip(text = "${incident.node} (${incident.region})", modifier = Modifier.align(Alignment.CenterVertically))
            TextButton(onClick = onSnooze4h, enabled = actionsEnabled) {
                Text("Snooze 4h", color = AppColors.textSecondary)
            }
            if (onMuteForever != null) {
                TextButton(onClick = onMuteForever, enabled = actionsEnabled) {
                    Text("Mute permanently", color = AppColors.textMuted)
                }
            }
            nonSnoozeActions.forEachIndexed { idx, action ->
                if (idx == 0) {
                    Button(
                        onClick = { onActionClick(action) },
                        enabled = actionsEnabled,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppColors.primary,
                            contentColor = AppColors.onStatus
                        )
                    ) {
                        if (isRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = AppColors.onStatus
                            )
                            Spacer(Modifier.width(Spacing.xs))
                        }
                        Text(action.label)
                    }
                } else {
                    FilledTonalButton(
                        onClick = { onActionClick(action) },
                        enabled = actionsEnabled
                    ) {
                        Text(action.label)
                    }
                }
            }
        }
    }
}
