package com.opsdeck.app.ui.components

import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Snooze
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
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

internal fun alertSummary(critical: Int, warnings: Int, info: Int, hidden: Int = 0): String = listOfNotNull(
    if (critical > 0) "$critical critical" else null,
    if (warnings > 0) "$warnings warning${if (warnings == 1) "" else "s"}" else null,
    if (info > 0) "$info info" else null
).joinToString(" · ").ifEmpty { if (hidden > 0) "No new alerts" else "All nodes are fine" }

internal fun hiddenAlertsText(snoozed: Int, muted: Int): String = listOfNotNull(
    if (snoozed > 0) "$snoozed snoozed" else null,
    if (muted > 0) "$muted muted" else null
).joinToString(" · ").ifEmpty { "Nothing needs your attention." }

/** The button says what happens, not which tool does it. */
internal fun TriageAction.plainLabel(): String = when (label) {
    "Sync UFW" -> "Reload firewall"
    "Preview renew" -> "Show certificate"
    "SSH terminal" -> "Open terminal"
    else -> label
}

/** Quick fixes that interrupt service or change something elsewhere get a confirmation step before running. */
private val disruptiveQuickFixes = setOf("Reboot Node", "Sync UFW", "Sync DNS")

/** Kept by the screen: a quick fix goes on when the sheet is closed, and a sheet that is opened again still shows it. */
@Stable
class QuickFixState {
    var runningIncidentId by mutableStateOf<String?>(null)
    var output by mutableStateOf<String?>(null)
    internal var isSheetOpen = false
}

@Composable
fun HealthAlertsSheet(
    healthScore: Int,
    alerts: List<FleetAlert>,
    onDismiss: () -> Unit,
    onDismissAlert: (String) -> Unit,
    onMuteAlert: ((String) -> Unit)? = null,
    mutedCount: Int = 0,
    /** Alerts put off for some hours; with none left to show, the sheet says so instead of "nothing". */
    snoozedCount: Int = 0,
    onUnmuteAll: (() -> Unit)? = null,
    onClearAllAlerts: () -> Unit,
    onExecuteQuickFix: (suspend (FleetAlert) -> String)? = null,
    incidents: List<TriageIncident>? = null,
    // Long-lived scope from the caller so quick fixes survive the sheet closing
    actionScope: CoroutineScope? = null,
    quickFixState: QuickFixState? = null,
    /** Gets the result of a quick fix that ends while no alerts are shown. */
    onResultWhenClosed: (String) -> Unit = {}
) {
    val sheetScope = rememberCoroutineScope()
    val scope = actionScope ?: sheetScope
    val fixState = quickFixState ?: remember { QuickFixState() }
    DisposableEffect(fixState) {
        fixState.isSheetOpen = true
        onDispose {
            fixState.isSheetOpen = false
            fixState.output = null
        }
    }
    val runningIncidentId = fixState.runningIncidentId
    val lastActionOutput = fixState.output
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
        if (fixState.runningIncidentId != null) return
        val fix = onExecuteQuickFix
        if (fix == null) {
            onDismissAlert(incidentId)
            return
        }
        fixState.runningIncidentId = incidentId
        scope.launch {
            try {
                val result = try {
                    fix(alert)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "${alert.quickFixAction} failed on ${alert.hostname}: ${e.localizedMessage ?: e.javaClass.simpleName}"
                }
                if (fixState.isSheetOpen) {
                    fixState.output = result
                } else {
                    onResultWhenClosed(result)
                }
            } finally {
                fixState.runningIncidentId = null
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
            subtitle = alertSummary(critical, warnings, rankedIncidents.size - critical - warnings, hidden = snoozedCount + mutedCount),
            icon = Icons.Default.NotificationsActive,
            iconTint = scoreLevel.color(),
            onClose = onDismiss,
            actions = {
                if (rankedIncidents.isNotEmpty()) {
                    MoreMenu(label = "More alert actions") { close ->
                        MoreMenuItem("Snooze all for 4 hours", Icons.Default.Snooze, onClick = {
                            close()
                            onClearAllAlerts()
                        })
                    }
                }
            }
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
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
                            text = "Result",
                            style = MaterialTheme.typography.labelLarge,
                            color = DarkAppPalette.textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { fixState.output = null }) {
                            Icon(imageVector = Icons.Default.Clear, contentDescription = "Close result", tint = DarkAppPalette.textSecondary)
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
                        title = "No alerts",
                        message = hiddenAlertsText(snoozedCount, mutedCount)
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
        }
        if (mutedCount > 0 && onUnmuteAll != null) {
            Spacer(Modifier.height(Spacing.sm))
            TextButton(
                onClick = onUnmuteAll,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg)
            ) {
                Text(if (mutedCount == 1) "Show 1 muted alert again" else "Show $mutedCount muted alerts again", color = AppColors.textSecondary)
            }
        }
        Spacer(Modifier.height(Spacing.xl))
    }

    pendingConfirmation?.let { (alert, incidentId) ->
        val isFirewall = alert.quickFixAction == "Sync UFW"
        val isDns = alert.quickFixAction == "Sync DNS"
        ConfirmActionDialog(
            title = when {
                isDns -> "Correct the DNS record of ${alert.hostname}?"
                isFirewall -> "Reload firewall on ${alert.hostname}?"
                else -> "Reboot ${alert.hostname}?"
            },
            message = when {
                isDns -> "The record at Cloudflare is set to the public IP of ${alert.hostname}. Without a Cloudflare token in Settings it is only checked."
                isFirewall -> "If a saved ufw rule blocks SSH, you can lose access to ${alert.hostname}."
                else -> "All SSH and proxy sessions on ${alert.hostname} disconnect until it comes back online."
            },
            confirmLabel = if (isDns) "Correct" else if (isFirewall) "Reload" else "Reboot",
            icon = if (isDns) Icons.Default.Dns else if (isFirewall) Icons.Default.Warning else Icons.Default.RestartAlt,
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
    val openNode = remember(incident.actions) { incident.actions.find { it.kind == TriageActionKind.OPEN_NODE_DETAIL } }
    val mainAction = remember(incident.actions) { incident.actions.firstOrNull { it.kind != TriageActionKind.SNOOZE } }

    AppCard(contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.xs, top = Spacing.xs, bottom = Spacing.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StatusDot(level = level, size = 10.dp, pulse = level == StatusLevel.CRITICAL)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = incident.plainProblem(),
                    style = MaterialTheme.typography.titleSmall,
                    color = AppColors.textPrimary
                )
                Text(
                    text = listOf(incident.node, incident.region, incident.severity.severityLabel()).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppColors.textSecondary
                )
            }
            MoreMenu(label = "More for ${incident.plainProblem()} on ${incident.node}") { close ->
                if (openNode != null && openNode != mainAction) {
                    MoreMenuItem("Open node", Icons.Default.Dns, enabled = actionsEnabled, onClick = {
                        close()
                        onActionClick(openNode)
                    })
                }
                if (onMuteForever != null) {
                    MoreMenuItem("Mute for good", Icons.Default.NotificationsOff, enabled = actionsEnabled, onClick = {
                        close()
                        onMuteForever()
                    })
                }
            }
        }
        Text(
            text = incident.why,
            style = MaterialTheme.typography.bodyMedium,
            color = AppColors.textSecondary,
            modifier = Modifier.padding(top = Spacing.xs, end = Spacing.md)
        )
        // Wraps instead of cutting a label off on narrow screens or with a large font
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (mainAction != null) {
                FilledTonalButton(onClick = { onActionClick(mainAction) }, enabled = actionsEnabled) {
                    if (isRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(Spacing.sm))
                    }
                    Text(mainAction.plainLabel())
                }
            }
            TextButton(onClick = onSnooze4h, enabled = actionsEnabled) {
                Text("Snooze 4 h", color = AppColors.textSecondary)
            }
        }
    }
}
