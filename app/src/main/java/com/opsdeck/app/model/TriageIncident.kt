package com.opsdeck.app.model

import androidx.compose.runtime.Immutable

/** Alias matching FleetHealthMonitor's active alert model. */
typealias ActiveAlert = FleetAlert

enum class TriageActionKind {
    SSH_TERMINAL,
    PREVIEW_RENEW,
    DNS_CHECK,
    PRUNE_LOGS,
    SNOOZE,
    OPEN_NODE_DETAIL
}

@Immutable
data class TriageAction(
    val label: String,
    val kind: TriageActionKind
)

@Immutable
data class TriageIncident(
    val id: String,                 // stable: "<hostname>|<category>"
    val node: String,
    val region: String,
    val category: String,           // reuse FleetHealthMonitor category names
    val severity: String,           // "CRITICAL" | "WARNING" | "INFO"
    val priority: Int,              // 0..100, clamped
    val why: String,                // non-empty human sentence
    val etaHuman: String?,          // e.g. "~14h", "6 days", null if unknown
    val firstSeenMs: Long,
    val actions: List<TriageAction>, // reuse existing remediation callbacks
    val isForecast: Boolean = false // still below the limit; it only grows fast enough to reach it in [etaHuman]
)
