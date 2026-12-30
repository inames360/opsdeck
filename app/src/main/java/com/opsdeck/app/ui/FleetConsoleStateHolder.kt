package com.opsdeck.app.ui

import com.opsdeck.app.model.FleetNodeSupport
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import com.opsdeck.app.model.FleetAlert
import com.opsdeck.app.model.IncidentTriageEngine
import com.opsdeck.app.model.NodeAlertIds
import com.opsdeck.app.model.SecurityPreferences

/**
 * Self-contained Compose state holder (resolving DEBT-02) that encapsulates alert dismissal
 * and 4-hour incident snooze state persistence (`dismissed_alerts_json`) outside [MainScreen]
 * without requiring an AndroidX ViewModelFactory so Robolectric / Compose tests remain zero-boilerplate.
 */
@Stable
class FleetConsoleStateHolder(
    private val securityPrefs: SecurityPreferences
) {
    val dismissedAlertIds = mutableStateListOf<String>().apply { addAll(savedIds()) }

    private fun savedIds(): List<String> = try {
        FleetNodeSupport.gson.fromJson<List<String>>(
            securityPrefs.dismissedAlertsJson,
            FleetNodeSupport.STRING_LIST_TYPE
        ) ?: emptyList()
    } catch (e: Exception) {
        com.opsdeck.app.model.SafeLog.d("FleetConsoleStateHolder", "L33: ${e.javaClass.simpleName}")
        emptyList()
    }

    /** Reads what is saved again: with a file, nodes can get other names, and their muted alerts with them. */
    fun reload() {
        val saved = savedIds()
        if (saved == dismissedAlertIds.toList()) return
        dismissedAlertIds.clear()
        dismissedAlertIds.addAll(saved)
    }

    /**
     * Snapshot-state clock advanced by [tick]. derivedStateOf only re-runs when snapshot state it reads changes, so
     * reading System.currentTimeMillis() directly meant expired snoozes never came back until the alert list changed.
     */
    var nowMs by mutableLongStateOf(System.currentTimeMillis())
        private set

    val snoozedUntil: Map<String, Long> by derivedStateOf {
        IncidentTriageEngine.parseSnoozedMap(dismissedAlertIds)
    }

    val dismissedSnapshot: Set<String> by derivedStateOf {
        val now = nowMs
        dismissedAlertIds.mapNotNull { entry ->
            val atIdx = entry.lastIndexOf('@')
            if (atIdx > 0) {
                val id = entry.substring(0, atIdx)
                val until = entry.substring(atIdx + 1).toLongOrNull() ?: 0L
                if (until > now) id else null
            } else {
                entry
            }
        }.toSet()
    }

    fun persistDismissedAlerts() {
        try {
            securityPrefs.dismissedAlertsJson = FleetNodeSupport.gson.toJson(dismissedAlertIds.toList())
        } catch (e: Exception) { com.opsdeck.app.model.SafeLog.w("FleetConsoleStateHolder", "catch", e) }
    }

    fun snoozeIncidentForFourHours(id: String, nowMs: Long = System.currentTimeMillis()) {
        val untilMs = nowMs + IncidentTriageEngine.DEFAULT_SNOOZE_DURATION_MS
        dismissedAlertIds.removeAll { it == id || it.startsWith("$id@") }
        dismissedAlertIds.add(IncidentTriageEngine.encodeSnoozeEntry(id, untilMs))
        persistDismissedAlerts()
    }

    /** Alerts that come back by themselves. A snooze is kept under the id of the alert and of the incident; one of them counts. */
    val snoozedIncidentCount: Int by derivedStateOf {
        snoozedUntil.count { (id, until) -> '|' in id && until > nowMs && until < PERMANENT_MUTE_THRESHOLD_MS }
    }

    /** A mute is kept twice as well. */
    val mutedIncidentCount: Int by derivedStateOf {
        snoozedUntil.count { (id, until) -> '|' in id && until >= PERMANENT_MUTE_THRESHOLD_MS }
    }

    fun muteIncidentPermanently(id: String) {
        dismissedAlertIds.removeAll { it == id || it.startsWith("$id@") }
        dismissedAlertIds.add(IncidentTriageEngine.encodeSnoozeEntry(id, PERMANENT_MUTE_UNTIL_MS))
        persistDismissedAlerts()
    }

    /** Muted and snoozed alerts are kept by the name of the node, so they move with it. */
    fun renameHost(oldName: String, newName: String) {
        val renamed = dismissedAlertIds.map { NodeAlertIds.renamed(it, oldName, newName) }
        if (renamed == dismissedAlertIds.toList()) return
        dismissedAlertIds.clear()
        dismissedAlertIds.addAll(renamed)
        persistDismissedAlerts()
    }

    /** Its node was removed. */
    fun forgetHost(name: String) {
        if (dismissedAlertIds.removeAll { NodeAlertIds.isAbout(it, name) }) persistDismissedAlerts()
    }

    fun unmuteAllPermanent() {
        val changed = dismissedAlertIds.removeAll { entry ->
            val atIdx = entry.lastIndexOf('@')
            atIdx > 0 && (entry.substring(atIdx + 1).toLongOrNull() ?: 0L) >= PERMANENT_MUTE_THRESHOLD_MS
        }
        if (changed) persistDismissedAlerts()
    }

    /** Advances the clock and drops snoozes that have expired, so their incidents reappear. */
    fun tick(now: Long = System.currentTimeMillis()) {
        nowMs = now
        val changed = dismissedAlertIds.removeAll { entry ->
            val atIdx = entry.lastIndexOf('@')
            atIdx > 0 && (entry.substring(atIdx + 1).toLongOrNull() ?: 0L) <= now
        }
        if (changed) persistDismissedAlerts()
    }

    fun pruneResolvedOrExpired(allAlerts: List<FleetAlert>, nowMs: Long = System.currentTimeMillis()) {
        val liveIds = allAlerts.map { it.id }.toSet()
        val changed = dismissedAlertIds.removeAll { entry ->
            val atIdx = entry.lastIndexOf('@')
            if (atIdx > 0) {
                val until = entry.substring(atIdx + 1).toLongOrNull() ?: 0L
                until <= nowMs
            } else {
                entry !in liveIds
            }
        }
        if (changed) {
            persistDismissedAlerts()
        }
    }

    /** Returns milliseconds until the earliest temporary snooze expires, or null if none are active (zero idle polling). */
    fun nextSnoozeExpiryDelayMs(currentMs: Long = System.currentTimeMillis()): Long? {
        // Entries are encoded "id@untilMs" (IncidentTriageEngine.encodeSnoozeEntry); parse with the same codec
        val earliest = IncidentTriageEngine.parseSnoozedMap(dismissedAlertIds).values
            .filter { it < PERMANENT_MUTE_THRESHOLD_MS }
            .minOrNull() ?: return null
        return (earliest - currentMs).coerceAtLeast(1_000L)
    }
}

@Composable
fun rememberFleetConsoleStateHolder(securityPrefs: SecurityPreferences): FleetConsoleStateHolder {
    val holder = remember(securityPrefs) { FleetConsoleStateHolder(securityPrefs) }
    val nextExpiryDelayMs = holder.nextSnoozeExpiryDelayMs()
    LaunchedEffect(holder, nextExpiryDelayMs) {
        val waitMs = nextExpiryDelayMs ?: return@LaunchedEffect
        delay(waitMs)
        holder.tick()
    }
    return holder
}

private const val PERMANENT_MUTE_UNTIL_MS = 4_102_444_800_000L // Year 2100
private const val PERMANENT_MUTE_THRESHOLD_MS = 3_000_000_000_000L
