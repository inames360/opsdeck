package com.opsdeck.app.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import com.opsdeck.app.model.SafeLog
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.opsdeck.app.model.AlertSeverity
import com.opsdeck.app.model.FleetDataRepository
import com.opsdeck.app.model.FleetHealthMonitor
import com.opsdeck.app.model.FleetMetricsHistory
import com.opsdeck.app.model.IncidentTriageEngine
import com.opsdeck.app.model.OutagePolicy
import com.opsdeck.app.model.SshEngine
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Background CoroutineWorker that periodically probes the configured fleet,
 * persists updated telemetry to EncryptedSharedPreferences, evaluates health score & alerts,
 * and posts a system notification when critical node outages or high CPU/RAM alerts occur.
 */
class FleetSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        // One fleet sync at a time: a periodic run that overlaps a manual "Sync now" is skipped (the manual one is
        // already doing the work); a manual run waits for a running periodic one. Avoids interleaved cache writes
        // and duplicate critical-alert notifications.
        if (!com.opsdeck.app.model.AppMode.areServerChecksAllowed(com.opsdeck.app.model.AppContainer.get(applicationContext).securityPreferences)) {
            return Result.success(workDataOf(KEY_ERROR_MESSAGE to "Skipped: the server tools are hidden", KEY_TIMESTAMP_MS to System.currentTimeMillis()))
        }
        val isManual = tags.contains(TAG_ONETIME_SYNC)
        if (!isManual && !runLock.tryLock()) {
            return Result.success(workDataOf(KEY_ERROR_MESSAGE to "Skipped: another fleet sync is running", KEY_TIMESTAMP_MS to System.currentTimeMillis()))
        }
        if (isManual) runLock.lock()
        return try {
            doWorkLocked(isManual = isManual)
        } finally {
            // Nobody is looking at the app: an idle session would keep waking the radio with keepalives
            if (!com.opsdeck.app.model.SshEngine.isAppInForeground) com.opsdeck.app.model.SshConnectionManager.disconnectIdleBackgroundSessions("worker_done")
            runLock.unlock()
        }
    }

    private suspend fun doWorkLocked(isManual: Boolean): Result = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val startNanos = System.nanoTime()
        try {
            com.opsdeck.app.model.SafeLog.init(applicationContext)
            // 1. Initialize SSH credentials and routing mode safely
            val prefs = com.opsdeck.app.model.AppContainer.get(applicationContext).securityPreferences
            if (!isManual) {
                val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val interactive = pm?.isInteractive ?: true
                val deviceIdle = pm?.isDeviceIdleMode == true
                val lowPower = prefs.loadVpnSettings().lowPowerBatteryMode
                val vpnProbeActive = com.opsdeck.app.vpn.OpsDeckVpnService.isProbeOrFailoverActive
                val decision = FleetSyncBatteryPolicy.evaluate(
                    nowMs = startMs,
                    lastSuccessMs = prefs.lastWorkSyncTimestamp,
                    interactive = interactive,
                    deviceIdle = deviceIdle,
                    lowPower = lowPower,
                    vpnProbeActive = vpnProbeActive,
                    maxSkipAgeMs = FleetSyncBatteryPolicy.DEFAULT_FLEET_MAX_SKIP_AGE_MS,
                    osPowerSaveMode = pm?.isPowerSaveMode == true
                )
                if (decision != FleetSyncBatteryPolicy.Decision.RUN) {
                    SafeLog.d("FleetSyncWorker", "Skipping periodic fleet sync: decision=$decision interactive=$interactive idle=$deviceIdle lowPower=$lowPower vpnProbe=$vpnProbeActive")
                    return@withContext Result.success(
                        workDataOf(
                            KEY_ERROR_MESSAGE to "Skipped ($decision)",
                            KEY_TIMESTAMP_MS to startMs
                        )
                    )
                }
            }
            val requestedMode = inputData.getString(KEY_ROUTING_MODE)?.takeIf { it.isNotBlank() }
            val workerRoutingMode = com.opsdeck.app.model.SshRuntimeContext.normalizeRoutingMode(
                prefs.routingMode.ifBlank { requestedMode }
            )
            com.opsdeck.app.model.SshRuntimeContext.ensureInitialized(applicationContext, workerRoutingMode)
            SshEngine.loadIdentity(applicationContext)

            // Without any SSH credential every node would look "offline": skip instead of raising false outage alerts
            val hasGlobalCredentials = prefs.sshPrivateKey.isNotBlank() || prefs.sshPassword.isNotEmpty()
            val hasHostCredentials = prefs.loadHostSshOverrides().values.any { it.hasCustomAuth }
            if (!hasGlobalCredentials && !hasHostCredentials) {
                prefs.lastWorkSyncTimestamp = System.currentTimeMillis()
                prefs.lastWorkSyncSummary = "Not checked: no SSH key or password is saved"
                return@withContext Result.success(
                    workDataOf(
                        KEY_ERROR_MESSAGE to "No SSH credentials configured; background sync skipped.",
                        KEY_TIMESTAMP_MS to System.currentTimeMillis()
                    )
                )
            }

            // 2. Load saved fleet inventory (empty fleet in VPN-only setups skips cleanly instead of failing)
            val currentNodes = FleetDataRepository.loadSavedNodes(applicationContext)
            if (currentNodes.isEmpty()) {
                prefs.lastWorkSyncTimestamp = System.currentTimeMillis()
                prefs.lastWorkSyncSummary = "Not checked: there are no nodes yet"
                return@withContext Result.success(
                    workDataOf(
                        KEY_ERROR_MESSAGE to "No fleet nodes configured; background sync skipped.",
                        KEY_TIMESTAMP_MS to System.currentTimeMillis()
                    )
                )
            }

            // 3. Report initial progress to UI observers
            setProgress(
                workDataOf(
                    KEY_PROGRESS_PERCENT to 10,
                    KEY_PROGRESS_STAGE to "Initializing SSH probe across ${currentNodes.size} nodes..."
                )
            )

            // 4. Probe nodes with bounded concurrency (max 4 parallel probes across distinct servers)
            // If this is a background periodic run (not an explicit user "Run Worker Now" one-time sync) and the
            // foreground live dashboard already probed the fleet within the last 15 seconds, reuse the fresh snapshot
            // instead of hammering all 10 servers over SSH a second time.
            val total = currentNodes.size
            val isManualOneTimeSync = tags.contains(TAG_ONETIME_SYNC)
            val newestProbeMs = currentNodes.maxOfOrNull { it.resources.probedAtMs } ?: 0L
            val recentlyProbedByForeground = !isManualOneTimeSync &&
                newestProbeMs > 0L &&
                (startMs - newestProbeMs) in 0L..FOREGROUND_FRESHNESS_WINDOW_MS &&
                currentNodes.any { it.status.equals("online", ignoreCase = true) }

            val updatedNodes = if (recentlyProbedByForeground) {
                setProgress(
                    workDataOf(
                        KEY_PROGRESS_PERCENT to 80,
                        KEY_PROGRESS_STAGE to "Reusing fresh foreground telemetry (${total} nodes)..."
                    )
                )
                currentNodes
            } else {
                val concurrencyGate = Semaphore(MAX_CONCURRENT_NODE_PROBES)
                val completedCount = AtomicInteger(0)

                com.opsdeck.app.model.SshRuntimeContext.withRoutingMode(workerRoutingMode) {
                val checked = coroutineScope {
                    currentNodes.map { node ->
                        async(Dispatchers.IO) {
                            concurrencyGate.withPermit {
                                val refreshed = FleetDataRepository.refreshNodeTelemetry(node)
                                val done = completedCount.incrementAndGet()
                                val pct = 15 + ((done * 65) / total.coerceAtLeast(1))
                                setProgress(
                                    workDataOf(
                                        KEY_PROGRESS_PERCENT to pct,
                                        KEY_PROGRESS_STAGE to "Probed ${node.hostname} ($done/$total)..."
                                    )
                                )
                                refreshed
                            }
                        }
                    }.awaitAll()
                }
                OutagePolicy.withSecondTry(
                    before = currentNodes,
                    after = checked,
                    waitMs = if (isManual) OutagePolicy.SECOND_TRY_AFTER_MS else OutagePolicy.BACKGROUND_SECOND_TRY_AFTER_MS
                ) { FleetDataRepository.refreshNodeTelemetry(it) }
                }
            }

            // 5. Optional DNS verification if requested in inputData
            val verifyDns = inputData.getBoolean(KEY_VERIFY_DNS, true)
            val finalNodes = if (verifyDns) {
                setProgress(
                    workDataOf(
                        KEY_PROGRESS_PERCENT to 85,
                        KEY_PROGRESS_STAGE to "Verifying Cloudflare DNS records..."
                    )
                )
                FleetDataRepository.verifyDnsReadOnly(updatedNodes)
            } else {
                updatedNodes
            }

            // 6. Persist updated fleet cache, chart history and last sync timestamp
            // Merge telemetry onto the latest saved list so edits made during this run (Re-IP, add/edit host) survive
            val persistedNodes = FleetDataRepository.mergeTelemetryIntoLatest(applicationContext, finalNodes)
            FleetDataRepository.saveNodesCache(applicationContext, persistedNodes)
            // What the screen checked a moment ago is recorded already
            if (!recentlyProbedByForeground) FleetMetricsHistory.record(applicationContext, persistedNodes, forcePersist = true)
            val onlineCount = persistedNodes.count { it.status.equals("online", ignoreCase = true) }
            val alerts = FleetHealthMonitor.generateAlerts(persistedNodes)
            val healthScore = FleetHealthMonitor.calculateHealthScore(persistedNodes, alerts)
            val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)

            prefs.lastWorkSyncTimestamp = System.currentTimeMillis()
            // Same wording as the live line in Settings
            prefs.lastWorkSyncSummary = "$onlineCount of $total nodes online"

            // 7. Do not spin-retry when all nodes are unreachable (saves battery when offline/roaming)
            val criticalAlerts = alerts.filter { it.severity == AlertSeverity.CRITICAL }

            // 8. Notify only about critical alerts that are new, and never about those the user muted or snoozed
            val snoozedUntil = IncidentTriageEngine.parseSnoozedJson(prefs.dismissedAlertsJson)
            val notice = AlertNotice.of(
                told = prefs.lastCriticalAlertFingerprint,
                alerts = criticalAlerts.filterNot { IncidentTriageEngine.isHiddenByUser(it, snoozedUntil, System.currentTimeMillis()) }
            )
            if (notice.clearsOld) cancelCriticalAlertNotification()
            val posted = notice.fresh.isNotEmpty() && prefs.backgroundNotificationsEnabled && postCriticalAlertNotification(
                healthScore = healthScore,
                onlineCount = onlineCount,
                totalCount = total,
                criticalSummary = AlertNotice.allGone(persistedNodes, notice) ?: notice.summary
            )
            // Only remember new alerts once the user actually saw them (e.g. not while notifications are denied)
            val toldAlerts = if (posted) notice.toldNow else notice.toldBefore
            if (toldAlerts != prefs.lastCriticalAlertFingerprint) prefs.lastCriticalAlertFingerprint = toldAlerts

            setProgress(
                workDataOf(
                    KEY_PROGRESS_PERCENT to 100,
                    KEY_PROGRESS_STAGE to "Completed ($onlineCount/$total online, Health $healthScore%)"
                )
            )

            val output: Data = workDataOf(
                KEY_ONLINE_COUNT to onlineCount,
                KEY_TOTAL_COUNT to total,
                KEY_HEALTH_SCORE to healthScore,
                KEY_CRITICAL_ALERT_COUNT to criticalAlerts.size,
                KEY_DURATION_MS to durationMs,
                KEY_TIMESTAMP_MS to System.currentTimeMillis()
            )
            Result.success(output)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure(
                    workDataOf(
                        KEY_ERROR_MESSAGE to "Socket timeout after $runAttemptCount attempts: ${e.localizedMessage ?: "Timeout"}",
                        KEY_TIMESTAMP_MS to System.currentTimeMillis()
                    )
                )
            }
        } catch (e: IOException) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure(
                    workDataOf(
                        KEY_ERROR_MESSAGE to "Network I/O failure after $runAttemptCount attempts: ${e.localizedMessage ?: "IOException"}",
                        KEY_TIMESTAMP_MS to System.currentTimeMillis()
                    )
                )
            }
        } catch (e: Exception) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS && isTransientException(e)) {
                Result.retry()
            } else {
                Result.failure(
                    workDataOf(
                        KEY_ERROR_MESSAGE to (e.localizedMessage ?: e.javaClass.simpleName),
                        KEY_TIMESTAMP_MS to System.currentTimeMillis()
                    )
                )
            }
        }
    }

    /**
     * Required for the expedited one-time sync on Android 11 and lower, where WorkManager runs expedited work
     * as a foreground service; without it "Run Worker Now" fails immediately on those devices.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(
                    SYNC_PROGRESS_CHANNEL_ID,
                    "OpsDeck Background Sync",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, SYNC_PROGRESS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Syncing fleet telemetry")
            .setContentText("Probing fleet nodes over SSH…")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID_SYNC_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID_SYNC_PROGRESS, notification)
        }
    }

    private fun isTransientException(throwable: Throwable): Boolean {
        val msg = throwable.message?.lowercase().orEmpty()
        return msg.contains("timeout") ||
            msg.contains("timed out") ||
            msg.contains("connection reset") ||
            msg.contains("unreachable") ||
            msg.contains("connect failed")
    }

    private fun cancelCriticalAlertNotification() {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.cancel(NOTIFICATION_ID_CRITICAL)
    }

    private fun postCriticalAlertNotification(
        healthScore: Int,
        onlineCount: Int,
        totalCount: Int,
        criticalSummary: String
    ): Boolean {
        try {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "OpsDeck Fleet Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Critical server connectivity and resource alerts"
                }
                manager.createNotificationChannel(channel)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    applicationContext,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }

            val openAlerts = com.opsdeck.app.MainActivity.pageIntent(applicationContext, com.opsdeck.app.MainActivity.ServerPage.ALERTS)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val openIntent = android.app.PendingIntent.getActivity(
                applicationContext,
                NOTIFICATION_ID_CRITICAL,
                openAlerts,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("Fleet Alert • Health $healthScore% ($onlineCount/$totalCount Online)")
                .setContentText(criticalSummary)
                .setStyle(NotificationCompat.BigTextStyle().bigText(criticalSummary))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .build()

            manager.notify(NOTIFICATION_ID_CRITICAL, notification)
            return true
        } catch (_: SecurityException) {
            // Android 13+ POST_NOTIFICATIONS permission not granted; ignore gracefully
        } catch (e: Exception) { com.opsdeck.app.model.SafeLog.w("FleetSyncWorker", "catch", e) }
        return false
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK_NAME = "opsdeck_periodic_fleet_sync"
        const val UNIQUE_ONETIME_WORK_NAME = "opsdeck_onetime_fleet_sync"
        private val runLock = kotlinx.coroutines.sync.Mutex()
        const val TAG_FLEET_SYNC = "tag_opsdeck_fleet_sync"
        const val TAG_PERIODIC_SYNC = "tag_opsdeck_periodic_sync"
        const val TAG_ONETIME_SYNC = "tag_opsdeck_onetime_sync"

        const val KEY_ROUTING_MODE = "key_routing_mode"
        const val KEY_VERIFY_DNS = "key_verify_dns"
        const val KEY_PROGRESS_PERCENT = "key_progress_percent"
        const val KEY_PROGRESS_STAGE = "key_progress_stage"
        const val KEY_ONLINE_COUNT = "key_online_count"
        const val KEY_TOTAL_COUNT = "key_total_count"
        const val KEY_HEALTH_SCORE = "key_health_score"
        const val KEY_CRITICAL_ALERT_COUNT = "key_critical_alert_count"
        const val KEY_DURATION_MS = "key_duration_ms"
        const val KEY_TIMESTAMP_MS = "key_timestamp_ms"
        const val KEY_ERROR_MESSAGE = "key_error_message"

        const val MAX_RETRY_ATTEMPTS = 3
        const val MAX_CONCURRENT_NODE_PROBES = 4
        private const val FOREGROUND_FRESHNESS_WINDOW_MS = 15_000L
        private const val NOTIFICATION_CHANNEL_ID = "opsdeck_alerts_channel"
        private const val NOTIFICATION_ID_CRITICAL = 9101
        private const val SYNC_PROGRESS_CHANNEL_ID = "opsdeck_sync_channel"
        private const val NOTIFICATION_ID_SYNC_PROGRESS = 9102
    }
}
