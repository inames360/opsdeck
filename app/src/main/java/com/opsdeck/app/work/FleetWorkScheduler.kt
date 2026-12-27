package com.opsdeck.app.work

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.opsdeck.app.model.AppMode
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold

/**
 * High-level UI state representing the latest WorkManager sync status.
 */
@Immutable
data class FleetWorkUiState(
    val state: WorkInfo.State? = null,
    val isRunning: Boolean = false,
    val progressPercent: Int = 0,
    val progressStage: String = "Idle",
    val onlineCount: Int? = null,
    val totalCount: Int? = null,
    val healthScore: Int? = null,
    val durationMs: Long? = null,
    val lastError: String? = null,
    val runAttemptCount: Int = 0,
    /** A check the user asked for waits for a network, or for its next try. */
    val isWaiting: Boolean = false
)

/**
 * Central scheduler and observer for FleetSyncWorker Periodic and One-Time WorkRequests.
 */
object FleetWorkScheduler {

    private const val INITIAL_BACKOFF_SECONDS = 30L

    /**
     * Builds network and battery constraints for background fleet probing.
     */
    fun buildConstraints(
        requireUnmeteredWifi: Boolean = false,
        requiresBatteryNotLow: Boolean = true
    ): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (requireUnmeteredWifi) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .setRequiresBatteryNotLow(requiresBatteryNotLow)
            .build()
    }

    /**
     * Enqueues or updates the PeriodicWorkRequest (minimum 15 minutes per Android OS WorkManager spec)
     * with EXPONENTIAL backoff retry policy.
     */
    fun schedulePeriodicFleetSync(
        context: Context,
        intervalMinutes: Long = 15L,
        requireUnmeteredWifi: Boolean = false,
        verifyDns: Boolean = true,
        replaceIfExists: Boolean = true
    ) {
        val safeUserIntervalMinutes = intervalMinutes.coerceAtLeast(FleetSyncBatteryPolicy.MIN_WORKMANAGER_INTERVAL_MINUTES)
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        val lowPowerMode = prefs.loadVpnSettings().lowPowerBatteryMode
        val effectiveIntervalMinutes = FleetSyncBatteryPolicy.effectiveIntervalMinutes(safeUserIntervalMinutes, lowPowerMode)
        val flexIntervalMinutes = (effectiveIntervalMinutes / 3L).coerceAtLeast(5L)
        prefs.periodicSyncEnabled = true
        prefs.periodicSyncIntervalMinutes = safeUserIntervalMinutes.toInt()
        prefs.periodicSyncWifiOnly = requireUnmeteredWifi
        if (!AppMode.areServerChecksAllowed(prefs)) {
            WorkManager.getInstance(context).cancelUniqueWork(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME)
            return
        }

        val constraints = buildConstraints(
            requireUnmeteredWifi = requireUnmeteredWifi,
            requiresBatteryNotLow = true
        )

        val inputData = workDataOf(
            FleetSyncWorker.KEY_ROUTING_MODE to com.opsdeck.app.model.SshRuntimeContext.normalizeRoutingMode(prefs.routingMode),
            FleetSyncWorker.KEY_VERIFY_DNS to verifyDns
        )

        val periodicRequest = PeriodicWorkRequestBuilder<FleetSyncWorker>(
            repeatInterval = effectiveIntervalMinutes,
            repeatIntervalTimeUnit = TimeUnit.MINUTES,
            flexTimeInterval = flexIntervalMinutes,
            flexTimeIntervalUnit = TimeUnit.MINUTES
        )
            .setConstraints(constraints)
            .setInputData(inputData)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                INITIAL_BACKOFF_SECONDS,
                TimeUnit.SECONDS
            )
            .addTag(FleetSyncWorker.TAG_FLEET_SYNC)
            .addTag(FleetSyncWorker.TAG_PERIODIC_SYNC)
            .build()

        val policy = if (replaceIfExists) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME,
            policy,
            periodicRequest
        )
    }

    /**
     * Triggers an immediate expedited OneTimeWorkRequest for on-demand background sync.
     */
    fun triggerImmediateFleetSync(
        context: Context,
        verifyDns: Boolean = true
    ) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val storedMode = com.opsdeck.app.model.AppContainer.get(context).securityPreferences.routingMode
        val inputData = workDataOf(
            FleetSyncWorker.KEY_ROUTING_MODE to com.opsdeck.app.model.SshRuntimeContext.normalizeRoutingMode(storedMode),
            FleetSyncWorker.KEY_VERIFY_DNS to verifyDns
        )

        val oneTimeRequest = OneTimeWorkRequestBuilder<FleetSyncWorker>()
            .setConstraints(constraints)
            .setInputData(inputData)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                INITIAL_BACKOFF_SECONDS,
                TimeUnit.SECONDS
            )
            .addTag(FleetSyncWorker.TAG_FLEET_SYNC)
            .addTag(FleetSyncWorker.TAG_ONETIME_SYNC)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            FleetSyncWorker.UNIQUE_ONETIME_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            oneTimeRequest
        )
    }

    /**
     * Cancels periodic background probing.
     */
    fun cancelPeriodicFleetSync(context: Context) {
        val wm = WorkManager.getInstance(context)
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        prefs.periodicSyncEnabled = false
        wm.cancelUniqueWork(FleetSyncWorker.UNIQUE_PERIODIC_WORK_NAME)
        wm.cancelUniqueWork(UNIQUE_AI_SSL_WORK_NAME)
    }

    /**
     * Starts or stops the periodic checks after a setting or [AppMode] changed. Checks that rest because the server
     * tools are hidden come back with them, so the user's own switch is not touched.
     */
    fun applyServerChecks(context: Context) {
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        // Also a check that the user asked for and that still waits for a network
        if (!AppMode.areServerChecksAllowed(prefs)) WorkManager.getInstance(context).cancelUniqueWork(FleetSyncWorker.UNIQUE_ONETIME_WORK_NAME)
        if (!prefs.periodicSyncEnabled) return cancelPeriodicFleetSync(context)
        schedulePeriodicFleetSync(context, prefs.periodicSyncIntervalMinutes.toLong(), prefs.periodicSyncWifiOnly)
        scheduleAiAndSslWork(context, prefs.periodicSyncWifiOnly)
    }

    /** Stops a check that is running or waits for its turn. The periodic checks stay on: they are scheduled again after the cancel. */
    fun stopRunningFleetSync(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag(FleetSyncWorker.TAG_FLEET_SYNC)
        val prefs = com.opsdeck.app.model.AppContainer.get(context).securityPreferences
        if (prefs.periodicSyncEnabled) {
            schedulePeriodicFleetSync(context, prefs.periodicSyncIntervalMinutes.toLong(), prefs.periodicSyncWifiOnly)
        }
    }

    const val UNIQUE_AI_SSL_WORK_NAME = "OpsDeckAiAndSslPeriodicWork"
    const val TAG_AI_SSL_WORK = "ai_ssl_work"

    fun scheduleAiAndSslWork(
        context: Context,
        requireUnmeteredWifi: Boolean = false,
        replaceIfExists: Boolean = true
    ) {
        if (!AppMode.areServerChecksAllowed(com.opsdeck.app.model.AppContainer.get(context).securityPreferences)) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_AI_SSL_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (requireUnmeteredWifi) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val periodicRequest = PeriodicWorkRequestBuilder<AiHealthAndSslWorker>(
            repeatInterval = 6,
            repeatIntervalTimeUnit = TimeUnit.HOURS
        )
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                INITIAL_BACKOFF_SECONDS,
                TimeUnit.SECONDS
            )
            .addTag(TAG_AI_SSL_WORK)
            .build()

        val policy = if (replaceIfExists) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_AI_SSL_WORK_NAME,
            policy,
            periodicRequest
        )
    }

    /**
     * Emits a timestamp each time AiHealthAndSslWorker finishes a run so foreground UI refreshes its cached AI & SSL state.
     * Periodic work never enters SUCCEEDED (it goes RUNNING -> ENQUEUED) and its output data is always empty,
     * so completion is detected from the RUNNING -> not-running transition instead.
     */
    fun observeAiSslWorkTimestamp(context: Context): Flow<Long> {
        val appContext = context.applicationContext ?: context
        return WorkManager.getInstance(appContext)
            .getWorkInfosByTagFlow(TAG_AI_SSL_WORK)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
            .distinctUntilChanged()
            .runningFold(false to false) { (_, wasRunning), isRunning -> wasRunning to isRunning }
            .filter { (wasRunning, isRunning) -> wasRunning && !isRunning }
            .map { System.currentTimeMillis() }
    }

    /**
     * Observes all FleetSyncWorker jobs (both One-Time and Periodic) as a reactive Kotlin Flow
     * mapped to a clean, null-safe FleetWorkUiState for Jetpack Compose.
     */
    fun observeFleetWorkStatus(context: Context): Flow<FleetWorkUiState> {
        val appContext = context.applicationContext ?: context
        return WorkManager.getInstance(appContext)
            .getWorkInfosByTagFlow(FleetSyncWorker.TAG_FLEET_SYNC)
            .map { workInfos ->
                if (workInfos.isEmpty()) {
                    return@map FleetWorkUiState()
                }
                // Prioritize currently RUNNING work, then the newest finished one-time/periodic status,
                // avoiding pinning stale FAILED one-time runs when a newer periodic run has already succeeded.
                val lastSuccessTs = com.opsdeck.app.model.AppContainer.get(appContext).securityPreferences.lastWorkSyncTimestamp
                val periodicInfo = workInfos.firstOrNull { FleetSyncWorker.TAG_PERIODIC_SYNC in it.tags }
                val latestTerminal = workInfos
                    .filter { it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.SUCCEEDED }
                    .maxByOrNull { it.outputData.getLong(FleetSyncWorker.KEY_TIMESTAMP_MS, 0L) }
                // Periodic work never ends, so an old one-time result must not hide the newer periodic one
                val terminalTs = latestTerminal?.outputData?.getLong(FleetSyncWorker.KEY_TIMESTAMP_MS, 0L) ?: 0L
                val latestTerminalStale = latestTerminal != null && periodicInfo?.state == WorkInfo.State.ENQUEUED &&
                    lastSuccessTs > terminalTs + if (latestTerminal.state == WorkInfo.State.FAILED) 0L else 60_000L
                val waiting = workInfos.firstOrNull {
                    FleetSyncWorker.TAG_PERIODIC_SYNC !in it.tags && (it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED)
                }
                val activeOrLatest = workInfos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                    ?: (if (latestTerminalStale) periodicInfo else latestTerminal)
                    ?: workInfos.firstOrNull()
                    ?: return@map FleetWorkUiState()

                val progress = activeOrLatest.progress
                val output = activeOrLatest.outputData
                val isRunning = activeOrLatest.state == WorkInfo.State.RUNNING

                val progressPct = if (isRunning) {
                    progress.getInt(FleetSyncWorker.KEY_PROGRESS_PERCENT, 5)
                } else if (activeOrLatest.state == WorkInfo.State.SUCCEEDED) {
                    100
                } else {
                    0
                }

                val stageText = when (activeOrLatest.state) {
                    WorkInfo.State.RUNNING -> progress.getString(FleetSyncWorker.KEY_PROGRESS_STAGE) ?: "Probing fleet..."
                    WorkInfo.State.ENQUEUED -> "Scheduled (Waiting for constraints/interval)"
                    WorkInfo.State.BLOCKED -> "Blocked (Waiting for network)"
                    WorkInfo.State.SUCCEEDED -> "Last background sync succeeded"
                    WorkInfo.State.FAILED -> output.getString(FleetSyncWorker.KEY_ERROR_MESSAGE) ?: "Background sync failed"
                    WorkInfo.State.CANCELLED -> "Cancelled"
                }

                FleetWorkUiState(
                    state = activeOrLatest.state,
                    isRunning = isRunning,
                    progressPercent = progressPct,
                    progressStage = stageText,
                    onlineCount = output.getInt(FleetSyncWorker.KEY_ONLINE_COUNT, -1).takeIf { it >= 0 },
                    totalCount = output.getInt(FleetSyncWorker.KEY_TOTAL_COUNT, -1).takeIf { it >= 0 },
                    healthScore = output.getInt(FleetSyncWorker.KEY_HEALTH_SCORE, -1).takeIf { it >= 0 },
                    durationMs = output.getLong(FleetSyncWorker.KEY_DURATION_MS, -1L).takeIf { it >= 0L },
                    lastError = output.getString(FleetSyncWorker.KEY_ERROR_MESSAGE),
                    runAttemptCount = (if (isRunning) activeOrLatest else waiting ?: activeOrLatest).runAttemptCount,
                    isWaiting = waiting != null && !isRunning
                )
            }
    }

    /**
     * Schedules battery-friendly automatic AdBlock filter list refreshes every 72h (12h flex)
     * on unmetered Wi-Fi + battery-not-low only. Cancels the worker when AdBlock is disabled.
     */
    fun scheduleAdBlockRefresh(context: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) {
            wm.cancelUniqueWork(AdBlockRefreshWorker.UNIQUE_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<AdBlockRefreshWorker>(
            repeatInterval = 72,
            repeatIntervalTimeUnit = TimeUnit.HOURS,
            flexTimeInterval = 12,
            flexTimeIntervalUnit = TimeUnit.HOURS
        )
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                INITIAL_BACKOFF_SECONDS,
                TimeUnit.SECONDS
            )
            .addTag(AdBlockRefreshWorker.TAG_ADBLOCK_REFRESH)
            .build()
        wm.enqueueUniquePeriodicWork(
            AdBlockRefreshWorker.UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
        // If an existing cache file predates CACHE_FORMAT_VERSION, queue a one-time Wi-Fi upgrade refresh.
        val settings = runCatching {
            com.opsdeck.app.model.AppContainer.get(context).securityPreferences.loadVpnSettings()
        }.getOrNull() ?: return
        val enabledIds = settings.enabledAdBlockListIds
        val customUrls = settings.customAdBlockListUrls
        // Missing = no cache and not failed in the last 12 h, so a list that keeps failing can't re-download every
        // list on each launch. A never-attempted list is fetched on any connection (otherwise a fresh install waits
        // ~60h for EasyList); a list that failed before waits for Wi-Fi.
        val missingIds = com.opsdeck.app.vpn.AdBlockListManager.missingRemoteListIds(context, enabledIds, customUrls)
        val attempts = com.opsdeck.app.vpn.AdBlockListAttempts.read(context)
        val missingAfterFailure = missingIds.any { !com.opsdeck.app.vpn.AdBlockListAttempts.isNeverAttempted(attempts[it]) }
        val outdated = com.opsdeck.app.vpn.AdBlockListManager.hasOutdatedCacheFormat(
            context = context,
            enabledListIds = enabledIds,
            customUrls = customUrls,
            geositeAdsEnabled = settings.effectiveGeositeAdsEnabled
        )
        if (missingIds.isNotEmpty() || outdated) {
            val oneTimeConstraints = when {
                missingAfterFailure -> constraints
                // Only the geosite switch makes them outdated: until the lists are fetched again most ads are not blocked
                outdated && com.opsdeck.app.vpn.AdBlockListManager.hasOutdatedCacheFormat(context, enabledIds, customUrls, geositeAdsEnabled = true) -> constraints
                else -> Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()
            }
            val upgradeRequest = OneTimeWorkRequestBuilder<AdBlockRefreshWorker>()
                .setConstraints(oneTimeConstraints)
                .setInputData(workDataOf(AdBlockRefreshWorker.KEY_ONLY_MISSING to true))
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    INITIAL_BACKOFF_SECONDS,
                    TimeUnit.SECONDS
                )
                .addTag(AdBlockRefreshWorker.TAG_ADBLOCK_REFRESH)
                .build()
            wm.enqueueUniqueWork(
                "${AdBlockRefreshWorker.UNIQUE_WORK_NAME}_FormatUpgrade",
                // A waiting run knows only the lists that were on when it was made, and would hold back a new one
                ExistingWorkPolicy.REPLACE,
                upgradeRequest
            )
        }
    }

    /**
     * Emits a timestamp each time AdBlockRefreshWorker finishes a run (RUNNING -> not-running)
     * so an open VpnViewModel refreshes cached domain counts and freshness labels live.
     */
    fun observeAdBlockRefreshTimestamp(context: Context): Flow<Long> {
        val appContext = context.applicationContext ?: context
        return WorkManager.getInstance(appContext)
            .getWorkInfosByTagFlow(AdBlockRefreshWorker.TAG_ADBLOCK_REFRESH)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
            .distinctUntilChanged()
            .runningFold(false to false) { (_, wasRunning), isRunning -> wasRunning to isRunning }
            .filter { (wasRunning, isRunning) -> wasRunning && !isRunning }
            .map { System.currentTimeMillis() }
    }
}
