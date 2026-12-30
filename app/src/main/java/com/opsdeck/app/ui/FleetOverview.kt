package com.opsdeck.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.FleetHealthMonitor
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.FleetPoint
import com.opsdeck.app.model.IncidentTriageEngine
import com.opsdeck.app.model.MetricSample
import com.opsdeck.app.model.TriageIncident
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.ui.components.StatusLevel
import com.opsdeck.app.ui.components.level
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the pages say about all nodes together. Worked out once here, so that no two pages can disagree. */
@Immutable
internal data class FleetOverview(
    val samples: Map<String, List<MetricSample>>,
    val series: List<FleetPoint>,
    val beats: Map<String, List<StatusLevel>>,
    val activeAlerts: List<FleetAlert>,
    /** The alerts and forecasts in the order of their weight, with those about certificates. The bell counts these. */
    val incidents: List<TriageIncident>,
    val healthScore: Int
) {
    val criticalCount: Int = incidents.count { it.severity == AlertSeverity.CRITICAL }
    val warningCount: Int = incidents.count { it.severity == AlertSeverity.WARNING }
    val hasCritical: Boolean = criticalCount > 0 || activeAlerts.any { it.severity == AlertSeverity.CRITICAL }

    fun historyOf(hostname: String): List<MetricSample> = samples[hostname.lowercase()].orEmpty()
}

/** [isAlertsOpen]: the times in the list of alerts are worked out anew when it opens. */
@Composable
internal fun rememberFleetOverview(fleet: FleetUiState, console: FleetConsoleStateHolder, isAlertsOpen: Boolean): FleetOverview {
    val context = LocalContext.current
    val nodes = fleet.nodes
    val revision by FleetMetricsHistory.revision.collectAsStateWithLifecycle()
    val isLoaded = remember { FleetMetricsHistory.isLoadedInMemory() }
    var series by remember { mutableStateOf(if (isLoaded) FleetMetricsHistory.fleetSeries(context, nodes.size) else emptyList()) }
    var samples by remember { mutableStateOf(if (isLoaded) FleetMetricsHistory.allNodeSamples(context) else emptyMap()) }
    LaunchedEffect(revision, nodes.size) {
        val (newSeries, newSamples) = withContext(Dispatchers.IO) {
            FleetMetricsHistory.fleetSeries(context, nodes.size) to FleetMetricsHistory.allNodeSamples(context)
        }
        series = newSeries
        samples = newSamples
    }
    val beats = remember(samples) { samples.mapValues { (_, ofNode) -> ofNode.takeLast(24).map { it.level() } } }

    val allAlerts = remember(nodes) { FleetHealthMonitor.generateAlerts(nodes) }
    // An import can give nodes other names. Their muted alerts are saved under these by then
    val names = remember(nodes) { nodes.map { it.hostname } }
    var knownNames by remember { mutableStateOf(names) }
    LaunchedEffect(names) {
        if (names != knownNames) console.reload()
        knownNames = names
    }
    LaunchedEffect(allAlerts, fleet.savedNodesLoaded) {
        if (fleet.savedNodesLoaded) console.pruneResolvedOrExpired(allAlerts)
    }
    val dismissed = console.dismissedSnapshot
    val activeAlerts = remember(allAlerts, dismissed) { allAlerts.filter { it.id !in dismissed } }
    // Expired snoozes are dropped by the minute tick of the console, which changes snoozedUntil and ranks again here
    val snoozedUntil = console.snoozedUntil
    val incidents = remember(nodes, activeAlerts, samples, fleet.sslCerts, snoozedUntil, isAlertsOpen) {
        IncidentTriageEngine.rankForNodes(
            nodes = nodes,
            alerts = activeAlerts,
            history = samples,
            certs = fleet.sslCerts,
            snoozedUntil = snoozedUntil,
            nowMs = System.currentTimeMillis()
        )
    }
    val healthScore = remember(nodes, activeAlerts) { FleetHealthMonitor.calculateHealthScore(nodes, activeAlerts) }
    return remember(samples, series, beats, activeAlerts, incidents, healthScore) {
        FleetOverview(samples, series, beats, activeAlerts, incidents, healthScore)
    }
}
