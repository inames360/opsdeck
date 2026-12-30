package com.opsdeck.app.vpn

import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.vpn.TunnelEffect.AfterFailedStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * What happens after a failed start. A start by the user ends with the error on the screen, or on the server that ran
 * before when there was one: choosing a server that does not start must not cost the connection. An unattended one, at
 * night for example, is tried again, and if that does not help a notification says that the VPN is off.
 */
internal class VpnStartRetry(
    private val requests: VpnStartRequestTracker,
    private val userWantsVpn: () -> Boolean,
    private val notifyStopped: (String) -> Unit,
    /** Keeps the traffic of the apps inside the VPN until the next try. */
    private val holdTraffic: () -> Unit = {},
    /** Ends the VPN interface: nothing is tried any more, so apps must not stay cut off. */
    private val releaseTraffic: () -> Unit = {},
    /** Runs the block unless a request newer than the given start ID came in; checked and started in one step. */
    private val launch: (Int, suspend () -> Unit) -> Unit,
    /** Says what follows, or null when newer work took over. */
    private val decide: suspend (startId: Int, attempt: VpnStartAttempt, canGoBack: Boolean, canRetry: Boolean) -> AfterFailedStart? =
        { startId, attempt, canGoBack, canRetry ->
            if (startId == requests.latestStartId && currentCoroutineContext().isActive) TunnelMachine.afterFailedStart(attempt, canGoBack, canRetry) else null
        }
) {
    suspend fun onFailed(
        startId: Int,
        snapshot: VpnRuntimeSnapshot,
        attempt: VpnStartAttempt,
        canRetry: Boolean = true,
        coreFailed: Boolean = false,
        /** Connects the server that ran before the user chose another one. */
        goBack: (suspend () -> Unit)? = null,
        startAgain: suspend (VpnStartAttempt) -> Unit
    ) {
        when (val next = decide(startId, attempt, goBack != null, canRetry)) {
            // Newer work takes the interface and the status over
            null -> requests.finish(startId)
            TunnelEffect.GoBack -> {
                holdTraffic()
                requests.waiting(snapshot.copy(state = VpnConnectionState.CONNECTING))
                if (goBack != null) launch(startId, goBack)
            }
            is TunnelEffect.TryAgain -> tryAgain(startId, snapshot, attempt, next.waitMs, startAgain)
            TunnelEffect.GiveUp -> {
                releaseTraffic()
                if (coreFailed) requests.coreStartFailed(startId, snapshot) else requests.fail(startId, snapshot)
                if (attempt.unattended) notifyStopped(snapshot.statusMessage)
            }
        }
    }

    private fun tryAgain(
        startId: Int,
        snapshot: VpnRuntimeSnapshot,
        attempt: VpnStartAttempt,
        waitMs: Long,
        startAgain: suspend (VpnStartAttempt) -> Unit
    ) {
        SafeLog.w(TAG, "Start failed, next try in ${waitMs / 1_000} s: ${snapshot.statusMessage}")
        VpnEventTimeline.record(VpnEventKind.WATCHDOG, snapshot.activeProfileName, "Could not connect, next try in ${waitMs / 1_000} s: ${snapshot.statusMessage}")
        holdTraffic()
        requests.waiting(snapshot.copy(state = VpnConnectionState.CONNECTING, statusMessage = "Trying again soon. ${snapshot.statusMessage}"))
        launch(startId) {
            delay(waitMs)
            if (userWantsVpn()) {
                startAgain(attempt.copy(number = attempt.number + 1))
            } else {
                decide(startId, attempt, false, false)
                releaseTraffic()
                requests.fail(startId, snapshot)
            }
        }
    }

    /** A running VPN whose core keeps stopping is turned off, and a notification says so. [reason] is shown to the user. */
    fun giveUp(reason: String, running: VpnRuntimeSnapshot) {
        releaseTraffic()
        requests.coreStartFailed(requests.latestStartId, VpnRuntimeSnapshot(
            state = VpnConnectionState.ERROR,
            activeProfileId = running.activeProfileId,
            activeProfileName = running.activeProfileName,
            statusMessage = reason,
            coreVersion = running.coreVersion
        ))
        notifyStopped(reason)
    }

    companion object {
        private const val TAG = "VpnStartRetry"
        internal val RETRY_DELAYS_MS get() = TunnelMachine.RETRY_DELAYS_MS
    }
}

/** Android refused the tunnel because the user has not (or no longer) allowed it; trying again cannot help. */
internal class VpnConsentRequiredException :
    IllegalStateException("VPN consent required — tap notification, tile, or widget to grant VPN permission")
