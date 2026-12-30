package com.opsdeck.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.opsdeck.app.config.VpnImportSignal
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.vpn.AdBlockListAttempts
import com.opsdeck.app.vpn.AdBlockListManager
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import kotlinx.coroutines.CancellationException

/**
 * Battery-friendly periodic worker that keeps enabled downloadable AdBlock filter lists
 * fresh in the background (Wi-Fi unmetered + battery-not-low only, every 72h).
 * Skips immediately with zero network traffic when AdBlock is disabled or lists were
 * updated within the last 48 hours.
 */
class AdBlockRefreshWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = AppContainer.get(applicationContext).securityPreferences
        val settings = prefs.loadVpnSettings()
        if (!settings.usesAdBlockLists()) {
            return Result.success()
        }

        val nowMs = System.currentTimeMillis()
        val enabledIds = settings.enabledAdBlockListIds
        val customUrls = settings.customAdBlockListUrls
        val onlyMissing = inputData.getBoolean(KEY_ONLY_MISSING, false)
        // Missing = no cache and not failed in the last 12 h. Only a list that was never attempted (fresh install, newly
        // ticked, new custom URL) skips the power-save and freshness gates, like an outdated cache format.
        val missingIds = AdBlockListManager.missingRemoteListIds(applicationContext, enabledIds, customUrls, nowMs)
        val attempts = AdBlockListAttempts.read(applicationContext)
        val brandNewMissing = missingIds.any { AdBlockListAttempts.isNeverAttempted(attempts[it]) }
        val outdatedIds = AdBlockListManager.outdatedRemoteListIds(
            context = applicationContext,
            enabledListIds = enabledIds,
            customUrls = customUrls,
            geositeAdsEnabled = settings.effectiveGeositeAdsEnabled
        )
        if (onlyMissing && missingIds.isEmpty() && outdatedIds.isEmpty() && runAttemptCount == 0) {
            return Result.success()
        }
        val bypassGates = outdatedIds.isNotEmpty() || brandNewMissing
        val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val listsAgeMs = nowMs - settings.adBlockLastUpdatedMs
        // A phone that is always in battery saver when this runs would otherwise never get new lists
        if (!bypassGates && pm?.isPowerSaveMode == true && listsAgeMs in 0 until STALE_AFTER_MS) {
            return Result.success()
        }
        // A retry finishes the run that already passed this gate
        if (!bypassGates && runAttemptCount == 0 &&
            settings.adBlockLastUpdatedMs > 0L &&
            // A negative age means that the clock was set back
            listsAgeMs in 0 until AdBlockListManager.AUTO_REFRESH_MIN_AGE_MS
        ) {
            return Result.success()
        }

        // Only run network downloads if at least one remote list (downloadable builtin or custom URL) is enabled
        val hasRemoteLists = settings.customAdBlockListUrls.any { it.isNotBlank() } ||
            AdBlockListManager.BUILTIN_LISTS.any { it.id in settings.enabledAdBlockListIds && it.url.isNotBlank() }
        if (!hasRemoteLists) {
            return Result.success()
        }

        // A retry downloads only the lists that failed; the missing-list run only the missing and outdated ones
        val failedIds = if (runAttemptCount > 0) {
            AdBlockListManager.failedRemoteListIds(applicationContext, enabledIds, customUrls).toSet()
        } else emptySet()
        val onlyListIds: Set<String>? = when {
            failedIds.isNotEmpty() -> failedIds
            onlyMissing -> (missingIds + outdatedIds).toSet()
            else -> null
        }
        if (onlyListIds != null && onlyListIds.isEmpty()) return Result.success()

        return try {
            val summary = AdBlockListManager.updateEnabledLists(
                context = applicationContext,
                enabledListIds = enabledIds,
                customUrls = customUrls,
                onlyListIds = onlyListIds,
                excludeGeositeAds = settings.effectiveGeositeAdsEnabled
            )
            val remoteResults = summary.results.filter { r ->
                AdBlockListManager.BUILTIN_LISTS.find { it.id == r.listId }?.url?.isNotBlank() != false
            }
            val succeeded = remoteResults.count { it.success }
            // A run for some lists marks all as fresh only once every enabled list is cached. Fetching a newly chosen
            // list does not make the older ones fresh: one millisecond tells the page that something changed. On a new
            // install there are no older ones, so the lists that did load count.
            val olderListsMs = settings.adBlockLastUpdatedMs
            val stamp = when {
                onlyMissing && olderListsMs > 0L -> olderListsMs + 1
                olderListsMs <= 0L || onlyListIds == null ||
                    AdBlockListManager.uncachedRemoteListIds(applicationContext, enabledIds, customUrls).isEmpty() -> summary.updatedAtMs
                else -> olderListsMs + 1
            }
            if (succeeded in 1 until remoteResults.size && runAttemptCount < 3) {
                // Some lists failed: retry soon with backoff rather than marking everything fresh for 48h+.
                SafeLog.w(TAG, "AdBlock auto-refresh partial ($succeeded/${remoteResults.size}); retrying")
                // The new lists count now: one host that is always unreachable must not hold back the others
                markFreshAndApply(prefs, stamp)
                Result.retry()
            } else if (succeeded > 0) {
                markFreshAndApply(prefs, stamp)
                SafeLog.i(
                    TAG,
                    "Auto-refreshed $succeeded/${remoteResults.size} AdBlock list(s) (${summary.totalUniqueDomains} unique domains)"
                )
                Result.success()
            } else {
                SafeLog.w(TAG, "AdBlock auto-refresh failed for all ${remoteResults.size} remote list(s)")
                if (runAttemptCount >= 3) Result.failure() else Result.retry()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SafeLog.w(TAG, "AdBlock auto-refresh error: ${e.message}", e)
            if (runAttemptCount >= 3) Result.failure() else Result.retry()
        }
    }

    private fun markFreshAndApply(
        prefs: com.opsdeck.app.model.SecurityPreferences,
        updatedAtMs: Long
    ) {
        prefs.updateVpnSettings { it.copy(adBlockLastUpdatedMs = updatedAtMs) }
        // A tunnel reads the lists only when it starts, so the VPN page has to offer a reconnect
        if (OpsDeckVpnService.state.value.adBlockEnabled) VpnImportSignal.markChanged()
        waitingSessionId = OpsDeckVpnService.state.value.sessionId
        applyWaiting(applicationContext)
    }

    companion object {
        private const val TAG = "AdBlockRefreshWorker"

        /** The connection that still runs with the old lists; 0 = none. A new one starts with the new lists anyway. */
        @Volatile
        internal var waitingSessionId = 0L

        /** Connects again with the new lists while nobody uses the phone. Called after a refresh and when the screen goes off. */
        fun applyWaiting(context: Context) {
            val snap = OpsDeckVpnService.state.value
            if (waitingSessionId == 0L || snap.sessionId != waitingSessionId) {
                waitingSessionId = 0L
                return
            }
            val latest = AppContainer.get(context).securityPreferences.loadVpnSettings()
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (shouldAutoApplyReload(
                    autoApplyEnabled = latest.adBlockAutoApplyRefresh,
                    isConnected = snap.state == VpnConnectionState.CONNECTED,
                    isAdBlockOn = snap.adBlockEnabled,
                    isScreenInteractive = pm?.isInteractive ?: true,
                    isProbeActive = OpsDeckVpnService.isProbeOrFailoverActive
                )
            ) {
                runCatching {
                    OpsDeckVpnService.startVpn(context, snap.activeProfileId, honorSwitchRule = false, unattended = true)
                    waitingSessionId = 0L
                    SafeLog.i(TAG, "Auto-reloaded active tunnel quietly after idle AdBlock refresh")
                }.onFailure { err ->
                    SafeLog.d(TAG, "Idle AdBlock auto-reload skipped: ${err.javaClass.simpleName}")
                }
            }
        }

        private const val STALE_AFTER_MS = 7 * 24 * 3_600_000L
        const val UNIQUE_WORK_NAME = "OpsDeckAdBlockRefreshWork"
        const val TAG_ADBLOCK_REFRESH = "adblock_refresh_work"
        /** One-time run that only fetches lists without a cache or with an old one (never all lists). */
        const val KEY_ONLY_MISSING = "only_missing_lists"

        internal fun shouldAutoApplyReload(
            autoApplyEnabled: Boolean,
            isConnected: Boolean,
            isAdBlockOn: Boolean,
            isScreenInteractive: Boolean,
            isProbeActive: Boolean
        ): Boolean = autoApplyEnabled && isConnected && isAdBlockOn && !isScreenInteractive && !isProbeActive
    }
}
