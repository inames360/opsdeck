package com.opsdeck.app.vpn

/**
 * Start-request and foreground bookkeeping for [OpsDeckVpnService], kept free of Android types so the lifecycle
 * rules can be unit tested:
 * - a successful tunnel start publishes CONNECTED and keeps the service started and in the foreground;
 * - a terminal start failure publishes the error and releases its start request (stopForeground + stopSelfResult);
 * - an Xray core start failure also clears "user wants VPN" so START_STICKY does not re-run a failing start.
 */
internal class VpnStartRequestTracker(
    private val publish: (VpnRuntimeSnapshot) -> Unit,
    private val syncSurfaces: () -> Unit,
    private val stopForegroundAndRemove: () -> Unit,
    private val stopSelfResult: (Int) -> Unit,
    private val setUserWantsVpn: (Boolean) -> Unit
) {
    /** Most recent startId delivered to onStartCommand; internal restarts reuse it. */
    @Volatile
    var latestStartId: Int = 0
        private set

    @Volatile
    var isForegroundActive: Boolean = false
        private set

    fun onStartCommand(startId: Int) {
        latestStartId = startId
    }

    fun onPromotedToForeground() {
        isForegroundActive = true
    }

    /** Stops the service only if [startId] is still the most recent start request (never kills a newer START). */
    fun finish(startId: Int) {
        if (startId == latestStartId) {
            isForegroundActive = false
            stopForegroundAndRemove()
        }
        stopSelfResult(startId)
    }

    /** Publishes a terminal start failure and releases this start request. */
    fun fail(startId: Int, snapshot: VpnRuntimeSnapshot) {
        publish(snapshot)
        syncSurfaces()
        finish(startId)
    }

    /** A failed start that is tried again soon: the service stays in the foreground meanwhile. */
    fun waiting(snapshot: VpnRuntimeSnapshot) {
        publish(snapshot)
        syncSurfaces()
    }

    /** Nothing changed for Android, but what the tile and the widget show may be old. */
    fun refresh() = syncSurfaces()

    /** Tunnel is up: publish it and stay a started foreground service (sticky restart, notification, TUN bind). */
    fun connected(snapshot: VpnRuntimeSnapshot) {
        publish(snapshot)
        syncSurfaces()
    }

    /** Xray core refused to start: terminal failure, so release the start request and stop the sticky restart loop. */
    fun coreStartFailed(startId: Int, snapshot: VpnRuntimeSnapshot) {
        // The refusal of an old start must not cancel the wish behind a newer one
        if (startId == latestStartId) setUserWantsVpn(false)
        fail(startId, snapshot)
    }
}
