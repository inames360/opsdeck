package com.opsdeck.app.model

import androidx.compose.runtime.Immutable
import com.opsdeck.app.ops.AlertKind
import com.opsdeck.app.ops.AlertSeverity
import com.opsdeck.app.ops.QuickFix

@Immutable
data class TriageIncident(
    /** Stays the same while the problem lasts, see [AlertKind.incidentId]. Snoozing and muting go by it. */
    val id: String,
    val node: String,
    val region: String,
    val kind: AlertKind,
    val severity: AlertSeverity,
    /** 0 to 100, the highest is shown first. */
    val priority: Int,
    val why: String,
    /** For example "~14h" or "6 days"; null when it cannot be said. */
    val etaHuman: String?,
    val firstSeenMs: Long,
    /** The first is the main button. */
    val actions: List<QuickFix>,
    /** Still below the limit; it only grows fast enough to reach it in [etaHuman]. */
    val isForecast: Boolean = false
)
